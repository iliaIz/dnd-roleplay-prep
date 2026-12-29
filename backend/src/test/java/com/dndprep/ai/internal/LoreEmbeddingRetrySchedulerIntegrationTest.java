package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.POST;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LoreEmbeddingRetrySchedulerIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final AiUsageLedger LEDGER = AiUsageLedger.AI_USAGE_LEDGER;
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final String BASE = "/api/v1/campaigns/";
    private static final long TIMEOUT_SECONDS = 20;

    @Autowired private DSLContext dsl;
    @Autowired private LoreEmbeddingRetryScheduler scheduler;

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.gemini.base-url", GEMINI::baseUrl);
        registry.add("app.gemini.api-key", () -> "test-gemini-key");
    }

    @BeforeEach
    void resetStub() {
        GEMINI.reset();
    }

    @AfterAll
    static void stopStub() {
        GEMINI.close();
    }

    @Test
    void resubmitsDueFailedPublicationAndStoresEmbedding() {
        Session owner = devLogin("retry_scheduler_owner");
        UUID campaignId = campaign(owner);
        GEMINI.respondWithError(429);
        UUID id = createLore(owner, campaignId);

        await("attempt 1 error", () -> ledger(owner).stream()
            .anyMatch(row -> "ERROR".equals(row.getStatus()) && attempt(row) == 1));
        await("failed publication for attempt 1", () -> {
            PublicationRow row = publication(id);
            return row != null && "FAILED".equals(row.status()) && row.attempts() != null
                && row.attempts() == 1 && row.completionDate() == null;
        });
        assertThat(GEMINI.requestCount()).isOne();
        assertThat(embedding(id)).isNull();

        GEMINI.respondWithSuccess();
        scheduler.resubmitDue();

        await("attempt 2 success", () -> ledger(owner).stream()
            .anyMatch(row -> "SUCCESS".equals(row.getStatus()) && attempt(row) == 2));
        await("embedding stored", () -> embedding(id) != null);
        await("completed publication", () -> {
            PublicationRow row = publication(id);
            return row != null && "COMPLETED".equals(row.status()) && row.completionDate() != null;
        });
        assertThat(GEMINI.requestCount()).isEqualTo(2);
        PublicationRow completed = publication(id);
        assertThat(completed.attempts()).isEqualTo(2);
        assertThat(dsl.select(L.EMBEDDING_MODEL).from(L).where(L.ID.eq(id)).fetchSingle().value1())
            .isEqualTo("gemini-embedding-001");
    }

    private UUID campaign(Session user) {
        var response = json(user, POST, "/api/v1/campaigns").body(Map.of("title", "City"))
            .retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        return UUID.fromString(response.getBody().required("id").asString());
    }

    private UUID createLore(Session user, UUID campaignId) {
        var response = json(user, POST, BASE + campaignId + "/lore").body(Map.of(
            "entryType", "NPC",
            "title", "Retry entry",
            "content", "Retry content."
        )).retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        return UUID.fromString(response.getBody().required("id").asString());
    }

    private List<AiUsageLedgerRecord> ledger(Session owner) {
        return dsl.selectFrom(LEDGER).where(LEDGER.USER_ID.eq(owner.userId()))
            .orderBy(LEDGER.CREATED_AT, LEDGER.ID).fetch();
    }

    private static int attempt(AiUsageLedgerRecord row) {
        return JSON.readTree(row.getMetadata().data()).required("attempt").intValue();
    }

    private Object embedding(UUID id) {
        return dsl.select(L.EMBEDDING).from(L).where(L.ID.eq(id)).fetchSingle().value1();
    }

    private PublicationRow publication(UUID loreId) {
        var payload = DSL.field(DSL.name("serialized_event"), String.class);
        List<PublicationRow> rows = dsl.select(
                DSL.field(DSL.name("status"), String.class),
                DSL.field(DSL.name("completion_attempts"), Integer.class),
                DSL.field(DSL.name("completion_date"), OffsetDateTime.class),
                payload)
            .from(DSL.table(DSL.name("public", "event_publication")))
            .where(DSL.field(DSL.name("event_type"), String.class)
                .eq("com.dndprep.campaign.LoreEntryContentChanged"))
            .and(payload.contains(loreId.toString()))
            .fetch(r -> new PublicationRow(r.value1(), r.value2(), r.value3(), r.value4()))
            .stream()
            .filter(row -> JSON.readTree(row.payload()).required("loreEntryId").asString()
                .equals(loreId.toString()))
            .toList();
        return rows.isEmpty() ? null : rows.getLast();
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for " + description, ex);
            }
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private record PublicationRow(String status, Integer attempts, OffsetDateTime completionDate, String payload) {
    }
}
