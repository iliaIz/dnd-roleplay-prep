package com.dndprep.campaign.internal;

import static com.dndprep.shared.jooq.generated.campaign.tables.Campaigns.CAMPAIGNS;
import static org.jooq.impl.DSL.currentOffsetDateTime;

import com.dndprep.campaign.LoreEmbeddingPort;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Records;
import org.springframework.stereotype.Repository;

@Repository
class LoreEmbeddingRepository implements LoreEmbeddingPort {

    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private final DSLContext dsl;

    LoreEmbeddingRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    @Override
    public Optional<Snapshot> findUnembedded(UUID loreEntryId) {
        return dsl.select(L.VERSION, L.TITLE, L.CONTENT, L.CAMPAIGN_ID, CAMPAIGNS.OWNER_ID)
            .from(L).join(CAMPAIGNS).on(CAMPAIGNS.ID.eq(L.CAMPAIGN_ID))
            .where(L.ID.eq(loreEntryId)).and(L.EMBEDDING.isNull())
            .fetchOptional(Records.mapping(Snapshot::new));
    }

    @Override
    public void storeIfCurrent(UUID loreEntryId, int version, float[] vector, String model) {
        dsl.update(L)
            .set(L.EMBEDDING, vector)
            .set(L.EMBEDDING_MODEL, model)
            .set(L.EMBEDDING_UPDATED_AT, currentOffsetDateTime())
            .where(L.ID.eq(loreEntryId)).and(L.VERSION.eq(version)).and(L.EMBEDDING.isNull())
            .execute();
    }
}
