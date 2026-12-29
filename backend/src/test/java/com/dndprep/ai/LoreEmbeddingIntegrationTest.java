package com.dndprep.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.table;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.campaign.LoreEntryContentChanged;
import com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LoreEmbeddingIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final AiUsageLedger LEDGER = AiUsageLedger.AI_USAGE_LEDGER;
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final String BASE = "/api/v1/campaigns/";
    private static final long TIMEOUT_SECONDS = 20;

    @Autowired private DSLContext dsl;
    @Autowired private TransactionTemplate transactions;
    @Autowired private ApplicationEventPublisher events;
    @Autowired private IncompleteEventPublications incompletePublications;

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
    void embedsCreatedAndEditedLoreAndSkipsUnchangedText() {
        Session owner = devLogin("embed_owner");
        UUID campaignId = campaign(owner);
        UUID id = createLore(owner, campaignId, "Harbor Gate", "The gate is guarded.");

        EmbeddingRow first = awaitEmbedding(id);
        assertThat(first.vector()).hasSize(768);
        assertThat(first.vector()[0]).isEqualTo(1.0f);
        assertThat(first.vector()[1]).isZero();
        assertThat(first.model()).isEqualTo("gemini-embedding-001");
        assertThat(first.updatedAt()).isNotNull();
        awaitCompletedPublication(id, 1);

        List<AiUsageLedgerRecord> ledger = ledger(owner);
        assertThat(ledger).hasSize(1);
        assertEmbeddingSuccess(ledger.getFirst(), owner, id, 1, 1);
        assertThat(GEMINI.requestCount()).isOne();
        var firstRequest = GEMINI.requests().getFirst();
        assertThat(firstRequest.method()).isEqualTo("POST");
        assertThat(firstRequest.path()).isEqualTo("/v1beta/models/gemini-embedding-001:batchEmbedContents");
        assertThat(firstRequest.model()).isEqualTo("gemini-embedding-001");
        assertThat(firstRequest.outputDimensionality()).isEqualTo(768);
        assertThat(firstRequest.body()).contains("Harbor Gate\\nThe gate is guarded.");

        JsonNode updated = response(json(owner, PUT, BASE + campaignId + "/lore/" + id).body(Map.of(
            "entryType", "NPC",
            "title", "Harbor Gate",
            "content", "The gate is now open.",
            "tags", List.of(),
            "pinned", false,
            "version", 1
        )), 200);
        assertThat(updated.required("version").intValue()).isEqualTo(2);

        await("ledger success for entry version 2", () -> ledger(owner).stream()
            .anyMatch(row -> "SUCCESS".equals(row.getStatus()) && entryVersion(row) == 2));
        awaitCompletedPublication(id, 2);
        assertThat(embeddable(id).updatedAt()).isNotNull();
        assertThat(GEMINI.requestCount()).isEqualTo(2);
        var secondRequest = GEMINI.requests().getLast();
        assertThat(secondRequest.model()).isEqualTo("gemini-embedding-001");
        assertThat(secondRequest.outputDimensionality()).isEqualTo(768);
        assertThat(secondRequest.body()).contains("Harbor Gate\\nThe gate is now open.");

        ledger = ledger(owner);
        assertThat(ledger).hasSize(2);
        assertEmbeddingSuccess(
            ledger.stream().filter(row -> entryVersion(row) == 2).findFirst().orElseThrow(),
            owner, id, 2, 1
        );

        int publicationsBefore = publications(id).size();
        JsonNode unchanged = response(json(owner, PUT, BASE + campaignId + "/lore/" + id).body(Map.of(
            "entryType", "NPC",
            "title", "Harbor Gate",
            "content", "The gate is now open.",
            "tags", List.of("port"),
            "pinned", true,
            "version", 2
        )), 200);
        assertThat(unchanged.required("version").intValue()).isEqualTo(3);
        assertThat(unchanged.required("pinned").booleanValue()).isTrue();
        assertThat(GEMINI.requestCount()).isEqualTo(2);
        assertThat(ledger(owner)).hasSize(2);
        assertThat(publications(id)).hasSize(publicationsBefore);
        assertThat(embeddable(id).model()).isEqualTo("gemini-embedding-001");
    }

    @Test
    void recordsErrorAndRetriesAfterStubFailure() {
        Session owner = devLogin("embed_retry_owner");
        UUID campaignId = campaign(owner);
        GEMINI.respondWithError(429);
        UUID id = createLore(owner, campaignId, "Retry entry", "Retry content.");

        await("attempt 1 error after 429", () -> hasLedger(owner, "ERROR", 1, 1));
        awaitFailedPublication(id, 1, 1);
        assertThat(GEMINI.requestCount()).isOne();
        assertThat(embeddable(id).vector()).isNull();

        GEMINI.respondWithError(500);
        resubmit(id, 1);
        await("attempt 2 error after 500", () -> hasLedger(owner, "ERROR", 1, 2));
        awaitFailedPublication(id, 1, 2);
        assertThat(GEMINI.requestCount()).isEqualTo(2);

        GEMINI.respondWithSuccess();
        resubmit(id, 1);
        await("attempt 3 success", () -> hasLedger(owner, "SUCCESS", 1, 3));
        awaitCompletedPublication(id, 1);
        assertThat(GEMINI.requestCount()).isEqualTo(3);
        assertThat(embeddable(id).vector()).hasSize(768);
        assertThat(embeddable(id).model()).isEqualTo("gemini-embedding-001");

        List<AiUsageLedgerRecord> rows = ledger(owner);
        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(this::attempt).containsExactlyInAnyOrder(1, 2, 3);
        List<AiUsageLedgerRecord> errors = rows.stream().filter(row -> "ERROR".equals(row.getStatus())).toList();
        assertThat(errors).hasSize(2);
        assertThat(errors).allSatisfy(row -> {
            assertThat(row.getModel()).isEqualTo("gemini-embedding-001");
            assertThat(row.getPromptVersion()).isEqualTo("lore-embedding-v1");
            assertThat(row.getInputTokens()).isZero();
            assertThat(row.getOutputTokens()).isZero();
            assertThat(row.getPrepSessionId()).isNull();
            assertThat(row.getAudioSeconds()).isEqualByComparingTo("0");
            assertThat(row.getUserId()).isEqualTo(owner.userId());
            assertThat(metadata(row).required("entry_version").intValue()).isOne();
        });
        var success = rows.stream().filter(row -> "SUCCESS".equals(row.getStatus())).findFirst().orElseThrow();
        assertEmbeddingSuccess(success, owner, id, 1, 3);
        Publication publication = publication(id, 1);
        assertThat(publication.completionDate()).isNotNull();
        assertThat(publication.completionAttempts()).isEqualTo(3);
    }

    @Test
    void givesUpAfterFiveFailedAttemptsAndCompletesPublication() {
        Session owner = devLogin("embed_giveup_owner");
        UUID campaignId = campaign(owner);
        GEMINI.respondWithError(500);
        UUID id = createLore(owner, campaignId, "Vanishing entry", "Never embedded.");

        await("attempt 1 error", () -> hasLedger(owner, "ERROR", 1, 1));
        awaitFailedPublication(id, 1, 1);
        assertThat(GEMINI.requestCount()).isOne();

        for (int attempt = 2; attempt <= 5; attempt++) {
            int expectedAttempts = attempt;
            int expectedAttempt = attempt;
            resubmit(id, 1);
            await("error attempt " + attempt, () -> hasLedger(owner, "ERROR", 1, expectedAttempt));
            if (attempt < 5) {
                awaitFailedPublication(id, 1, expectedAttempts);
            } else {
                awaitCompletedPublication(id, 1);
            }
        }

        assertThat(GEMINI.requestCount()).isEqualTo(5);
        List<AiUsageLedgerRecord> rows = ledger(owner);
        assertThat(rows).hasSize(5);
        assertThat(rows).extracting(this::attempt).containsExactlyInAnyOrder(1, 2, 3, 4, 5);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo("ERROR");
            assertThat(row.getOperationType()).isEqualTo("EMBEDDING");
            assertThat(row.getModel()).isEqualTo("gemini-embedding-001");
            assertThat(row.getPromptVersion()).isEqualTo("lore-embedding-v1");
            assertThat(row.getUserId()).isEqualTo(owner.userId());
            assertThat(row.getPrepSessionId()).isNull();
            assertThat(row.getOutputTokens()).isZero();
            assertThat(metadata(row).required("entry_version").intValue()).isOne();
        });
        EmbeddingRow row = embeddable(id);
        assertThat(row.vector()).isNull();
        assertThat(row.model()).isNull();
        assertThat(row.updatedAt()).isNull();
        Publication publication = publication(id, 1);
        assertThat(publication.completionDate()).isNotNull();
        assertThat(publication.completionAttempts()).isEqualTo(5);
    }

    @Test
    void ignoresStaleVersionAndDeletedEntryWithoutHttpOrLedgerRows() {
        Session owner = devLogin("embed_guard_owner");
        UUID campaignId = campaign(owner);
        UUID id = createLore(owner, campaignId, "Guarded entry", "Guarded content.");

        awaitCompletedPublication(id, 1);
        await("initial embedding", () -> embeddable(id).vector() != null);
        int ledgerBefore = ledger(owner).size();
        assertThat(ledgerBefore).isOne();
        Set<UUID> known = publicationIds(id);
        GEMINI.reset();

        dsl.update(L)
            .set(L.VERSION, 2)
            .setNull(L.EMBEDDING)
            .setNull(L.EMBEDDING_MODEL)
            .setNull(L.EMBEDDING_UPDATED_AT)
            .where(L.ID.eq(id))
            .execute();
        publish(new LoreEntryContentChanged(
            1, id, campaignId, owner.userId(), 1,
            LoreEntryContentChanged.contentHash("Guarded entry", "Guarded content."), Instant.now()
        ));
        Publication stale = awaitAddedPublications(id, known).getFirst();
        assertThat(stale.listenerId()).isEqualTo("ai.lore-embedding");
        assertThat(stale.completionDate()).isNotNull();
        assertThat(GEMINI.requestCount()).isZero();
        assertThat(ledger(owner)).hasSize(ledgerBefore);
        EmbeddingRow afterStale = embeddable(id);
        assertThat(afterStale.version()).isEqualTo(2);
        assertThat(afterStale.vector()).isNull();
        assertThat(afterStale.model()).isNull();
        assertThat(afterStale.updatedAt()).isNull();

        known = publicationIds(id);
        publish(new LoreEntryContentChanged(
            1, id, campaignId, owner.userId(), 2,
            LoreEntryContentChanged.contentHash("Guarded entry", "Different content."), Instant.now()
        ));
        Publication hashMismatch = awaitAddedPublications(id, known).getFirst();
        assertThat(hashMismatch.completionDate()).isNotNull();
        assertThat(GEMINI.requestCount()).isZero();
        assertThat(ledger(owner)).hasSize(ledgerBefore);
        assertThat(embeddable(id).vector()).isNull();

        known = publicationIds(id);
        dsl.delete(L).where(L.ID.eq(id)).execute();
        publish(new LoreEntryContentChanged(
            1, id, campaignId, owner.userId(), 2,
            LoreEntryContentChanged.contentHash("Guarded entry", "Deleted content."), Instant.now()
        ));
        Publication deleted = awaitAddedPublications(id, known).getFirst();
        assertThat(deleted.listenerId()).isEqualTo("ai.lore-embedding");
        assertThat(deleted.completionDate()).isNotNull();
        assertThat(GEMINI.requestCount()).isZero();
        assertThat(ledger(owner)).hasSize(ledgerBefore);
        assertThat(dsl.fetchCount(L, L.ID.eq(id))).isZero();
    }

    private void resubmit(UUID loreId, int entryVersion) {
        incompletePublications.resubmitIncompletePublications(publication ->
            publication.getStatus() == EventPublication.Status.FAILED
                && publication.getEvent() instanceof LoreEntryContentChanged event
                && event.loreEntryId().equals(loreId)
                && event.entryVersion() == entryVersion
        );
    }

    private void publish(LoreEntryContentChanged event) {
        transactions.executeWithoutResult(tx -> events.publishEvent(event));
    }

    private UUID campaign(Session user) {
        var response = json(user, POST, "/api/v1/campaigns").body(Map.of("title", "City"))
            .retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        return UUID.fromString(response.getBody().required("id").asString());
    }

    private UUID createLore(Session user, UUID campaignId, String title, String content) {
        var response = json(user, POST, BASE + campaignId + "/lore").body(Map.of(
            "entryType", "NPC",
            "title", title,
            "content", content
        )).retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        return UUID.fromString(response.getBody().required("id").asString());
    }

    private static JsonNode response(RestClient.RequestBodySpec request, int status) {
        var response = request.retrieve().onStatus(code -> code.isError(), (req, res) -> {}).toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        return response.getBody();
    }

    private List<AiUsageLedgerRecord> ledger(Session owner) {
        return dsl.selectFrom(LEDGER).where(LEDGER.USER_ID.eq(owner.userId()))
            .orderBy(LEDGER.CREATED_AT, LEDGER.ID).fetch();
    }

    private boolean hasLedger(Session owner, String status, int entryVersion, int attempt) {
        return ledger(owner).stream().anyMatch(row ->
            status.equals(row.getStatus()) && entryVersion(row) == entryVersion && attempt(row) == attempt);
    }

    private int entryVersion(AiUsageLedgerRecord row) {
        return metadata(row).required("entry_version").intValue();
    }

    private int attempt(AiUsageLedgerRecord row) {
        return metadata(row).required("attempt").intValue();
    }

    private JsonNode metadata(AiUsageLedgerRecord row) {
        return JSON.readTree(row.getMetadata().data());
    }

    private void assertEmbeddingSuccess(
        AiUsageLedgerRecord row, Session owner, UUID loreEntryId, int entryVersion, int attempt
    ) {
        assertThat(row.getOperationType()).isEqualTo("EMBEDDING");
        assertThat(row.getModel()).isEqualTo("gemini-embedding-001");
        assertThat(row.getPromptVersion()).isEqualTo("lore-embedding-v1");
        assertThat(row.getUserId()).isEqualTo(owner.userId());
        assertThat(row.getPrepSessionId()).isNull();
        assertThat(row.getInputTokens()).isZero();
        assertThat(row.getOutputTokens()).isZero();
        assertThat(row.getAudioSeconds()).isEqualByComparingTo("0");
        assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
        assertThat(row.getStatus()).isEqualTo("SUCCESS");
        JsonNode metadata = metadata(row);
        assertThat(metadata.size()).isEqualTo(4);
        assertThat(metadata.required("schema_version").intValue()).isOne();
        assertThat(metadata.required("lore_entry_id").asString()).isEqualTo(loreEntryId.toString());
        assertThat(metadata.required("entry_version").intValue()).isEqualTo(entryVersion);
        assertThat(metadata.required("attempt").intValue()).isEqualTo(attempt);
        String raw = row.getMetadata().data();
        assertThat(raw).doesNotContain("Harbor Gate").doesNotContain("guarded").doesNotContain("open");
    }

    private EmbeddingRow embeddable(UUID id) {
        var row = dsl.select(L.EMBEDDING, L.EMBEDDING_MODEL, L.EMBEDDING_UPDATED_AT, L.VERSION)
            .from(L).where(L.ID.eq(id)).fetchSingle();
        return new EmbeddingRow(row.value1(), row.value2(), row.value3(), row.value4());
    }

    private EmbeddingRow awaitEmbedding(UUID id) {
        await("embedding stored", () -> embeddable(id).vector() != null);
        return embeddable(id);
    }

    private List<Publication> publications(UUID loreId) {
        var payload = field(name("serialized_event"), String.class);
        return dsl.select(
                field(name("id"), UUID.class),
                field(name("listener_id"), String.class),
                field(name("completion_date"), OffsetDateTime.class),
                field(name("status"), String.class),
                field(name("completion_attempts"), Integer.class),
                payload)
            .from(table(name("public", "event_publication")))
            .where(field(name("event_type"), String.class)
                .eq("com.dndprep.campaign.LoreEntryContentChanged"))
            .and(payload.contains(loreId.toString()))
            .fetch(r -> new Publication(
                r.value1(), r.value2(), r.value3(), r.value4(), r.value5(), JSON.readTree(r.value6())))
            .stream()
            .filter(p -> p.event().required("loreEntryId").asString().equals(loreId.toString()))
            .toList();
    }

    private Set<UUID> publicationIds(UUID loreId) {
        Set<UUID> ids = new HashSet<>();
        publications(loreId).forEach(p -> ids.add(p.id()));
        return ids;
    }

    private Publication publication(UUID loreId, int entryVersion) {
        return publications(loreId).stream()
            .filter(p -> p.event().required("entryVersion").intValue() == entryVersion)
            .reduce((first, second) -> second)
            .orElseThrow(() -> new AssertionError("Missing publication for version " + entryVersion));
    }

    private void awaitCompletedPublication(UUID loreId, int entryVersion) {
        await("completed publication for version " + entryVersion, () -> publications(loreId).stream()
            .anyMatch(p -> p.event().required("entryVersion").intValue() == entryVersion
                && p.completionDate() != null));
    }

    private void awaitFailedPublication(UUID loreId, int entryVersion, int completionAttempts) {
        await("failed publication for version " + entryVersion, () -> publications(loreId).stream()
            .anyMatch(p -> p.event().required("entryVersion").intValue() == entryVersion
                && p.completionDate() == null
                && "FAILED".equals(p.status())
                && p.completionAttempts() != null
                && p.completionAttempts() == completionAttempts));
    }

    private List<Publication> awaitAddedPublications(UUID loreId, Set<UUID> known) {
        await("new publication completed", () -> {
            List<Publication> added = publications(loreId).stream()
                .filter(p -> !known.contains(p.id()))
                .toList();
            return !added.isEmpty() && added.stream().allMatch(p -> p.completionDate() != null);
        });
        return publications(loreId).stream().filter(p -> !known.contains(p.id())).toList();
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

    private record EmbeddingRow(float[] vector, String model, OffsetDateTime updatedAt, int version) {
    }

    private record Publication(
        UUID id,
        String listenerId,
        OffsetDateTime completionDate,
        String status,
        Integer completionAttempts,
        JsonNode event
    ) {
    }
}
