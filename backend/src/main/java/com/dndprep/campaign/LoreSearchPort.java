package com.dndprep.campaign;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Read-only hybrid-search view of lore entries. Every query is scoped to a campaign owned by the
 * given owner; candidate lists are ordered by each branch's relevance and limited per branch.
 */
public interface LoreSearchPort {

    record Query(String text, @Nullable LoreEntryType entryType, @Nullable String tag, int perBranchLimit) {}

    record Candidate(UUID entryId, String title, LoreEntryType entryType, List<String> tags, boolean pinned, String snippet) {}

    record Candidates(List<Candidate> fullText, List<Candidate> trigram, List<Candidate> vector) {}

    boolean campaignExists(UUID ownerId, UUID campaignId);

    /** Whether any lore entry of the owned campaign has an embedding (enables the VECTOR branch). */
    boolean hasEmbeddings(UUID ownerId, UUID campaignId);

    /** Runs the FTS and TRGM branches, plus VECTOR when {@code queryEmbedding} is non-null. */
    Candidates candidates(UUID ownerId, UUID campaignId, Query query, float @Nullable [] queryEmbedding);
}
