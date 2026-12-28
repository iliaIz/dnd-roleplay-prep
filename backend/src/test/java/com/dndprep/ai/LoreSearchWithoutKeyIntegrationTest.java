package com.dndprep.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

class LoreSearchWithoutKeyIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final AiUsageLedger LEDGER = AiUsageLedger.AI_USAGE_LEDGER;
    private static final String BASE = "/api/v1/campaigns/";
    private static final OffsetDateTime EMBEDDED_AT = OffsetDateTime.parse("2026-01-01T00:00:00Z");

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
    void answersFromTextBranchesWithoutHttpOrLedgerEvenWhenEmbeddingsExist() {
        Session owner = devLogin("search_no_key_owner");
        UUID campaignId = campaign(owner);
        float[] e0 = new float[768];
        e0[0] = 1.0f;
        insertLore(campaignId, new UUID(11L, 1L), "LOCATION", "Таверна «Пьяный гном»", "Здесь подают эль.",
            List.of(), false, e0);
        insertLore(campaignId, new UUID(11L, 2L), "LOCATION", "Таверна у моста", "Тихое место.",
            List.of(), false, null);
        assertThat(dsl.fetchCount(L, L.CAMPAIGN_ID.eq(campaignId).and(L.EMBEDDING.isNotNull()))).isOne();

        JsonNode page = search(owner, campaignId, "?q={q}", "таверна");
        assertThat(page.required("total").intValue()).isEqualTo(2);
        assertThat(page.required("page").intValue()).isZero();
        assertThat(page.required("size").intValue()).isEqualTo(20);
        List<JsonNode> items = page.required("items").valueStream().toList();
        assertThat(items).hasSize(2);
        assertThat(items).allSatisfy(item -> {
            assertThat(item.required("matchedBy").valueStream().map(JsonNode::asString).toList())
                .containsExactly("FTS", "TRGM");
            assertThat(item.required("snippet").asString()).isNotBlank();
        });
        assertThat(GEMINI.requestCount()).isZero();
        assertThat(dsl.fetchCount(LEDGER, LEDGER.USER_ID.eq(owner.userId()))).isZero();
    }

    private JsonNode search(Session user, UUID campaignId, String queryTemplate, Object... variables) {
        var response = json(user, GET, BASE + campaignId + "/lore/search" + queryTemplate, variables)
            .retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        return response.getBody();
    }

    private UUID campaign(Session user) {
        var response = json(user, POST, "/api/v1/campaigns").body(Map.of("title", "City"))
            .retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        return UUID.fromString(response.getBody().required("id").asString());
    }

    private void insertLore(UUID campaignId, UUID id, String entryType, String title, String content,
                            List<String> tags, boolean pinned, float[] embedding) {
        var insert = dsl.insertInto(L)
            .set(L.ID, id)
            .set(L.CAMPAIGN_ID, campaignId)
            .set(L.ENTRY_TYPE, entryType)
            .set(L.TITLE, title)
            .set(L.CONTENT, content)
            .set(L.TAGS, tags.toArray(String[]::new))
            .set(L.PINNED, pinned);
        if (embedding == null) {
            insert.execute();
        } else {
            insert.set(L.EMBEDDING, embedding)
                .set(L.EMBEDDING_MODEL, "gemini-embedding-001")
                .set(L.EMBEDDING_UPDATED_AT, EMBEDDED_AT)
                .execute();
        }
    }
}