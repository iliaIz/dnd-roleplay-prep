package com.dndprep.campaign.internal;

import static com.dndprep.shared.jooq.generated.campaign.tables.Campaigns.CAMPAIGNS;
import static org.jooq.impl.DSL.condition;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.select;

import com.dndprep.campaign.LoreEntryType;
import com.dndprep.campaign.LoreSearchPort;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.util.List;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class LoreSearchRepository implements LoreSearchPort {

    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final List<Field<?>> COLUMNS = List.of(L.ID, L.TITLE, L.ENTRY_TYPE, L.TAGS, L.PINNED, L.CONTENT);

    private final DSLContext dsl;

    LoreSearchRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    @Override
    public boolean campaignExists(UUID ownerId, UUID campaignId) {
        return dsl.fetchExists(CAMPAIGNS, ownedCampaign(ownerId, campaignId));
    }

    @Override
    public boolean hasEmbeddings(UUID ownerId, UUID campaignId) {
        return dsl.fetchExists(
            select(L.ID).from(L)
                .where(inOwnedCampaign(ownerId, campaignId))
                .and(L.EMBEDDING.isNotNull()));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Candidates candidates(UUID ownerId, UUID campaignId, Query query, float @Nullable [] queryEmbedding) {
        Condition filter = inOwnedCampaign(ownerId, campaignId);
        if (query.entryType() != null) {
            filter = filter.and(L.ENTRY_TYPE.eq(query.entryType().name()));
        }
        if (query.tag() != null) {
            filter = filter.and(L.TAGS.contains(new String[]{query.tag()}));
        }
        int limit = Math.max(1, query.perBranchLimit());
        String text = query.text();

        var fullText = dsl.select(COLUMNS).from(L)
            .where(filter)
            .and(condition("search_vector @@ websearch_to_tsquery('russian', {0})", text))
            .orderBy(field("ts_rank_cd(search_vector, websearch_to_tsquery('russian', {0}))", Double.class, text).desc(),
                L.ID.asc())
            .limit(limit)
            .fetch(row -> candidate(row, text));

        var trigram = dsl.select(COLUMNS).from(L)
            .where(filter)
            .and(L.TITLE.likeIgnoreCase("%" + text + "%").or(condition("title % {0}", text)))
            .orderBy(field("similarity(title, {0})", Double.class, text).desc(), L.ID.asc())
            .limit(limit)
            .fetch(row -> candidate(row, text));

        List<Candidate> vector = queryEmbedding == null ? List.of() :
            dsl.select(COLUMNS).from(L)
                .where(filter)
                .and(L.EMBEDDING.isNotNull())
                .orderBy(field("embedding <=> CAST({0} AS public.vector)", Double.class, vectorLiteral(queryEmbedding)).asc(),
                    L.ID.asc())
                .limit(limit)
                .fetch(row -> candidate(row, text));

        return new Candidates(fullText, trigram, vector);
    }

    private static Condition ownedCampaign(UUID ownerId, UUID campaignId) {
        return CAMPAIGNS.ID.eq(campaignId).and(CAMPAIGNS.OWNER_ID.eq(ownerId));
    }

    private static Condition inOwnedCampaign(UUID ownerId, UUID campaignId) {
        return L.CAMPAIGN_ID.in(select(CAMPAIGNS.ID).from(CAMPAIGNS).where(ownedCampaign(ownerId, campaignId)));
    }

    private static Candidate candidate(Record row, String query) {
        String title = row.get(L.TITLE);
        String content = row.get(L.CONTENT);
        return new Candidate(
            row.get(L.ID),
            title,
            LoreEntryType.valueOf(row.get(L.ENTRY_TYPE)),
            List.of(row.get(L.TAGS)),
            Boolean.TRUE.equals(row.get(L.PINNED)),
            LoreSnippets.of(query, title, content)
        );
    }

    private static String vectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 10 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }
}
