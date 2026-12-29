package com.dndprep.ai.internal;

import com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class AiUsageLedgerRepository {

    private static final AiUsageLedger LEDGER = AiUsageLedger.AI_USAGE_LEDGER;
    private static final String OPERATION_EMBEDDING = "EMBEDDING";
    private static final String OPERATION_LORE_LOOKUP = "LORE_LOOKUP";

    private final DSLContext dsl;
    private final JsonMapper jsonMapper;

    AiUsageLedgerRepository(DSLContext dsl, JsonMapper jsonMapper) {
        this.dsl = dsl;
        this.jsonMapper = jsonMapper;
    }

    void recordEmbedding(
        UUID userId,
        String model,
        String promptVersion,
        int inputTokens,
        int latencyMs,
        String status,
        UUID loreEntryId,
        int entryVersion,
        int attempt
    ) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("schema_version", 1);
        metadata.put("lore_entry_id", loreEntryId.toString());
        metadata.put("entry_version", entryVersion);
        metadata.put("attempt", attempt);

        dsl.insertInto(LEDGER)
            .set(LEDGER.ID, UUID.randomUUID())
            .set(LEDGER.USER_ID, userId)
            .setNull(LEDGER.PREP_SESSION_ID)
            .set(LEDGER.OPERATION_TYPE, OPERATION_EMBEDDING)
            .set(LEDGER.MODEL, model)
            .set(LEDGER.PROMPT_VERSION, promptVersion)
            .set(LEDGER.INPUT_TOKENS, Math.max(0, inputTokens))
            .set(LEDGER.OUTPUT_TOKENS, 0)
            .set(LEDGER.AUDIO_SECONDS, BigDecimal.ZERO)
            .set(LEDGER.LATENCY_MS, Math.max(0, latencyMs))
            .set(LEDGER.STATUS, status)
            .set(LEDGER.METADATA, JSONB.valueOf(jsonMapper.writeValueAsString(metadata)))
            .execute();
    }

    void recordLoreLookup(
        UUID userId,
        String model,
        String promptVersion,
        int inputTokens,
        int latencyMs,
        String status
    ) {
        // Search lookups carry no lore entry reference: metadata holds only the schema version.
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("schema_version", 1);

        dsl.insertInto(LEDGER)
            .set(LEDGER.ID, UUID.randomUUID())
            .set(LEDGER.USER_ID, userId)
            .setNull(LEDGER.PREP_SESSION_ID)
            .set(LEDGER.OPERATION_TYPE, OPERATION_LORE_LOOKUP)
            .set(LEDGER.MODEL, model)
            .set(LEDGER.PROMPT_VERSION, promptVersion)
            .set(LEDGER.INPUT_TOKENS, Math.max(0, inputTokens))
            .set(LEDGER.OUTPUT_TOKENS, 0)
            .set(LEDGER.AUDIO_SECONDS, BigDecimal.ZERO)
            .set(LEDGER.LATENCY_MS, Math.max(0, latencyMs))
            .set(LEDGER.STATUS, status)
            .set(LEDGER.METADATA, JSONB.valueOf(jsonMapper.writeValueAsString(metadata)))
            .execute();
    }
}
