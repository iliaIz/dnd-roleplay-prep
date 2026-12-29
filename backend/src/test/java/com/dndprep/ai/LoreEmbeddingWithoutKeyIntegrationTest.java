package com.dndprep.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.table;
import static org.springframework.http.HttpMethod.POST;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

class LoreEmbeddingWithoutKeyIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final AiUsageLedger LEDGER = AiUsageLedger.AI_USAGE_LEDGER;
    private static final String BASE = "/api/v1/campaigns/";

    @Autowired private DSLContext dsl;

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.gemini.base-url", GEMINI::baseUrl);
        registry.add("app.gemini.api-key", () -> "");
    }

    @AfterEach
    void noGeminiCalls() {
        assertThat(GEMINI.requestCount()).isZero();
    }

    @AfterAll
    static void stopStub() {
        GEMINI.close();
    }

    @Test
    void skipsHttpAndLedgerWhenApiKeyIsBlank() {
        Session owner = devLogin("embed_no_key_owner");
        var campaignResponse = json(owner, POST, "/api/v1/campaigns").body(Map.of("title", "City"))
            .retrieve().toEntity(JsonNode.class);
        assertThat(campaignResponse.getStatusCode().value()).isEqualTo(201);
        UUID campaignId = UUID.fromString(campaignResponse.getBody().required("id").asString());

        var loreResponse = json(owner, POST, BASE + campaignId + "/lore").body(Map.of(
            "entryType", "NPC",
            "title", "Without key",
            "content", "No Gemini calls should happen."
        )).retrieve().toEntity(JsonNode.class);
        assertThat(loreResponse.getStatusCode().value()).isEqualTo(201);
        UUID id = UUID.fromString(loreResponse.getBody().required("id").asString());

        await("publication completed without HTTP", () -> {
            var completions = dsl.select(field(name("completion_date"), OffsetDateTime.class))
                .from(table(name("public", "event_publication")))
                .where(field(name("event_type"), String.class)
                    .eq("com.dndprep.campaign.LoreEntryContentChanged"))
                .and(field(name("serialized_event"), String.class).contains(id.toString()))
                .fetch(field(name("completion_date"), OffsetDateTime.class));
            return !completions.isEmpty()
                && completions.stream().allMatch(java.util.Objects::nonNull);
        });

        var row = dsl.select(L.EMBEDDING, L.EMBEDDING_MODEL, L.EMBEDDING_UPDATED_AT)
            .from(L).where(L.ID.eq(id)).fetchSingle();
        assertThat(row.value1()).isNull();
        assertThat(row.value2()).isNull();
        assertThat(row.value3()).isNull();
        assertThat(dsl.fetchCount(LEDGER, LEDGER.USER_ID.eq(owner.userId()))).isZero();
        assertThat(GEMINI.requestCount()).isZero();
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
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
}
