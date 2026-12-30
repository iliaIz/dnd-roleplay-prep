package com.dndprep.ai.internal;

import com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class AiUsageLedgerRepository {

    static final String OPERATION_BLITZ = "BLITZ";
    static final String OPERATION_CHALLENGES = "CHALLENGES";
    static final String OPERATION_POST_SCENE_ANALYSIS = "POST_SCENE_ANALYSIS";
    static final String OPERATION_LIVE_SCENE = "LIVE_SCENE";

    private static final AiUsageLedger LEDGER = AiUsageLedger.AI_USAGE_LEDGER;
    private static final String OPERATION_EMBEDDING = "EMBEDDING";
    private static final String OPERATION_LORE_LOOKUP = "LORE_LOOKUP";

    private final DSLContext dsl;
    private final JsonMapper jsonMapper;

    AiUsageLedgerRepository(DSLContext dsl, JsonMapper jsonMapper) {
        this.dsl = dsl;
        this.jsonMapper = jsonMapper;
    }

    void recordTextOperation(
        UUID userId,
        @Nullable UUID prepSessionId,
        String operationType,
        String model,
        String promptVersion,
        int inputTokens,
        int outputTokens,
        int latencyMs,
        String status,
        UUID characterId,
        @Nullable Integer attempt
    ) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("schema_version", 1);
        metadata.put("character_id", characterId.toString());
        if (attempt != null) {
            metadata.put("attempt", attempt);
        }

        var insert = dsl.insertInto(LEDGER)
            .set(LEDGER.ID, UUID.randomUUID())
            .set(LEDGER.USER_ID, userId)
            .set(LEDGER.OPERATION_TYPE, operationType)
            .set(LEDGER.MODEL, model)
            .set(LEDGER.PROMPT_VERSION, promptVersion)
            .set(LEDGER.INPUT_TOKENS, Math.max(0, inputTokens))
            .set(LEDGER.OUTPUT_TOKENS, Math.max(0, outputTokens))
            .set(LEDGER.AUDIO_SECONDS, BigDecimal.ZERO)
            .set(LEDGER.LATENCY_MS, Math.max(0, latencyMs))
            .set(LEDGER.STATUS, status)
            .set(LEDGER.METADATA, JSONB.valueOf(jsonMapper.writeValueAsString(metadata)));
        if (prepSessionId == null) {
            insert.setNull(LEDGER.PREP_SESSION_ID);
        } else {
            insert.set(LEDGER.PREP_SESSION_ID, prepSessionId);
        }
        insert.execute();
    }

    void recordLiveScene(
        UUID userId,
        UUID prepSessionId,
        String model,
        String promptVersion,
        int inputTokens,
        int outputTokens,
        BigDecimal audioSeconds,
        int latencyMs,
        String status,
        UUID characterId,
        int resumptions,
        boolean skippedAnalysis
    ) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("schema_version", 1);
        metadata.put("character_id", characterId.toString());
        metadata.put("resumptions", Math.max(0, resumptions));
        metadata.put("skipped_analysis", skippedAnalysis);

        BigDecimal audio = audioSeconds == null || audioSeconds.signum() < 0
            ? BigDecimal.ZERO
            : audioSeconds;
        dsl.insertInto(LEDGER)
            .set(LEDGER.ID, UUID.randomUUID())
            .set(LEDGER.USER_ID, userId)
            .set(LEDGER.PREP_SESSION_ID, prepSessionId)
            .set(LEDGER.OPERATION_TYPE, OPERATION_LIVE_SCENE)
            .set(LEDGER.MODEL, model)
            .set(LEDGER.PROMPT_VERSION, promptVersion)
            .set(LEDGER.INPUT_TOKENS, Math.max(0, inputTokens))
            .set(LEDGER.OUTPUT_TOKENS, Math.max(0, outputTokens))
            .set(LEDGER.AUDIO_SECONDS, audio)
            .set(LEDGER.LATENCY_MS, Math.max(0, latencyMs))
            .set(LEDGER.STATUS, status)
            .set(LEDGER.METADATA, JSONB.valueOf(jsonMapper.writeValueAsString(metadata)))
            .execute();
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

    void recordVoiceLoreLookup(
        UUID userId,
        UUID prepSessionId,
        String model,
        String promptVersion,
        int latencyMs,
        String status,
        UUID characterId
    ) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("schema_version", 1);
        metadata.put("character_id", characterId.toString());

        dsl.insertInto(LEDGER)
            .set(LEDGER.ID, UUID.randomUUID())
            .set(LEDGER.USER_ID, userId)
            .set(LEDGER.PREP_SESSION_ID, prepSessionId)
            .set(LEDGER.OPERATION_TYPE, OPERATION_LORE_LOOKUP)
            .set(LEDGER.MODEL, model)
            .set(LEDGER.PROMPT_VERSION, promptVersion)
            .set(LEDGER.INPUT_TOKENS, 0)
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
