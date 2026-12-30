package com.dndprep.ai.internal;

import com.dndprep.campaign.LoreEntryType;
import com.dndprep.campaign.LoreSearchPort;
import com.dndprep.identity.CurrentUserProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Hybrid lore search: reads candidate branches through {@link LoreSearchPort} and fuses them with
 * Reciprocal Rank Fusion (k = 60, equal weights). The query embedding is synchronous and optional:
 * when the Gemini key or campaign embeddings are missing, or the call fails or times out, only the
 * FTS and TRGM branches contribute.
 */
@Service
class LoreSearchService {

    static final String PROMPT_VERSION = "lore-search-v1";
    static final int MAX_QUERY_LENGTH = 200;
    static final int MIN_PER_BRANCH = 50;
    // Campaigns hold at most ~500 lore entries; cap per-branch candidates so absurd page numbers cannot force unbounded fetches.
    static final int MAX_PER_BRANCH = 1000;
    static final int RRF_K = 60;

    private static final Logger log = LoggerFactory.getLogger(LoreSearchService.class);

    private final CurrentUserProvider users;
    private final LoreSearchPort lore;
    private final EmbeddingGateway gateway;
    private final AiUsageLedgerRepository ledger;

    LoreSearchService(
        CurrentUserProvider users,
        LoreSearchPort lore,
        EmbeddingGateway gateway,
        AiUsageLedgerRepository ledger
    ) {
        this.users = users;
        this.lore = lore;
        this.gateway = gateway;
        this.ledger = ledger;
    }

    LoreSearchPage search(
        UUID campaignId,
        String rawQuery,
        @Nullable LoreEntryType entryType,
        @Nullable String tag,
        int page,
        int size
    ) {
        String query = validate(rawQuery);
        UUID ownerId = users.requireCurrentUser().userId();
        if (!lore.campaignExists(ownerId, campaignId)) {
            throw new NoSuchElementException("Campaign not found");
        }
        float @Nullable [] queryEmbedding = embedQuery(ownerId, campaignId, query);
        var candidates = lore.candidates(
            ownerId,
            campaignId,
            new LoreSearchPort.Query(query, entryType, tag, perBranchLimit(page, size)),
            queryEmbedding
        );
        return fuse(candidates, page, size);
    }

    private static String validate(String rawQuery) {
        String query = rawQuery.strip();
        if (query.isEmpty()) {
            throw new InvalidSearchQueryException("q", "must not be blank");
        }
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new InvalidSearchQueryException("q", "size must be between 1 and 200");
        }
        return query;
    }

    static int perBranchLimit(int page, int size) {
        long needed = (long) page * size + size;
        return (int) Math.min(MAX_PER_BRANCH, Math.max(MIN_PER_BRANCH, needed));
    }

    private float @Nullable [] embedQuery(UUID ownerId, UUID campaignId, String query) {
        if (!gateway.isAvailable() || !lore.hasEmbeddings(ownerId, campaignId)) {
            return null;
        }
        long startNanos = System.nanoTime();
        try {
            var result = gateway.embedForSearch(query);
            recordLedger(ownerId, result.model(), result.inputTokens(), elapsedMillis(startNanos), "SUCCESS");
            return result.vector();
        } catch (Exception ex) {
            recordLedger(ownerId, gateway.model(), 0, elapsedMillis(startNanos), "ERROR");
            log.warn("Lore search query embedding failed: error={}", ex.getClass().getSimpleName());
            return null;
        }
    }

    private void recordLedger(UUID ownerId, String model, int inputTokens, int latencyMs, String status) {
        try {
            ledger.recordLoreLookup(ownerId, model, PROMPT_VERSION, inputTokens, latencyMs, status);
        } catch (RuntimeException ex) {
            log.warn("Lore search ledger write failed: error={}", ex.getClass().getSimpleName());
        }
    }

    private static int elapsedMillis(long startNanos) {
        long millis = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
        return (int) Math.min(Integer.MAX_VALUE, millis);
    }

    /** One candidate after RRF fusion; shared by HTTP search and live lookup_lore. */
    record RankedCandidate(
        LoreSearchPort.Candidate candidate,
        double score,
        List<LoreSearchItem.MatchedBy> matchedBy
    ) {
        private LoreSearchItem toItem() {
            LoreSearchPort.Candidate value = candidate;
            return new LoreSearchItem(
                value.entryId(),
                value.title(),
                value.entryType(),
                value.tags(),
                value.pinned(),
                score,
                matchedBy,
                value.snippet()
            );
        }
    }

    /** Pure RRF (k = 60, equal weights) ranking of the candidate branches. */
    static List<RankedCandidate> rankCandidates(LoreSearchPort.Candidates candidates) {
        Map<UUID, Fused> byEntryId = new HashMap<>();
        accumulate(byEntryId, candidates.fullText(), LoreSearchItem.MatchedBy.FTS);
        accumulate(byEntryId, candidates.trigram(), LoreSearchItem.MatchedBy.TRGM);
        accumulate(byEntryId, candidates.vector(), LoreSearchItem.MatchedBy.VECTOR);

        List<Fused> ranked = new ArrayList<>(byEntryId.values());
        ranked.sort(Comparator.comparingDouble(Fused::score).reversed()
            .thenComparing(fused -> fused.candidate().entryId().toString()));
        return ranked.stream().map(Fused::toRanked).toList();
    }

    private static LoreSearchPage fuse(LoreSearchPort.Candidates candidates, int page, int size) {
        List<RankedCandidate> ranked = rankCandidates(candidates);
        int total = ranked.size();
        long fromLong = (long) page * size;
        int from = (int) Math.min(total, fromLong);
        int to = (int) Math.min(total, fromLong + size);
        List<LoreSearchItem> items = ranked.subList(from, to).stream().map(RankedCandidate::toItem).toList();
        return new LoreSearchPage(items, page, size, total);
    }

    private static void accumulate(
        Map<UUID, Fused> byEntryId,
        List<LoreSearchPort.Candidate> branch,
        LoreSearchItem.MatchedBy source
    ) {
        for (int i = 0; i < branch.size(); i++) {
            LoreSearchPort.Candidate candidate = branch.get(i);
            double contribution = 1.0 / (RRF_K + i + 1);
            byEntryId.computeIfAbsent(candidate.entryId(), id -> new Fused(candidate))
                .add(source, contribution);
        }
    }

    private static final class Fused {

        private final LoreSearchPort.Candidate candidate;
        private final EnumSet<LoreSearchItem.MatchedBy> matchedBy = EnumSet.noneOf(LoreSearchItem.MatchedBy.class);
        private double score;

        private Fused(LoreSearchPort.Candidate candidate) {
            this.candidate = candidate;
        }

        private void add(LoreSearchItem.MatchedBy source, double contribution) {
            matchedBy.add(source);
            score += contribution;
        }

        private LoreSearchPort.Candidate candidate() {
            return candidate;
        }

        private double score() {
            return score;
        }

        private RankedCandidate toRanked() {
            return new RankedCandidate(candidate, score, List.copyOf(matchedBy));
        }
    }
}
