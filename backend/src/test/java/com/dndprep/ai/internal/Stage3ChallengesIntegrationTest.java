package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.GeminiStubServer;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = "test.stage3.context=challenges")
class Stage3ChallengesIntegrationTest extends AbstractStage3KeyedIntegrationTest {

    private static final String OP = "CHALLENGES";
    private static final String MODEL = "gemini-2.5-flash";
    private static final String PROMPT_VERSION = "challenges_v1";
    private static final String VALID_CHALLENGES = """
        {"challenges":[
          {"title":"  Мирный жест  ","triggerCue":"  Когда звучит клятва  "},
          {"title":"Тень сомнения","triggerCue":"Когда игрок медлит"},
          {"title":"Голос архива","triggerCue":"Когда игрок вспоминает о долге"}
        ]}
        """;

    @Test
    void generatesChallengesAtomicallyAndListsUpdatesAndReflectsThemInCheatSheet() throws Exception {
        Session owner = devLogin("stage3_challenges_owner");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        UUID pinned = createLore(owner, campaign, "Архив", "Архив хранит клятву стражи.", true);
        String base = characterBase(campaign, character);

        GEMINI.respondWithText(VALID_CHALLENGES, 150, 40);
        JsonNode generated = post(owner, base + "/challenges/generate", null, 201);
        assertThat(generated.propertyNames()).containsExactlyInAnyOrder("sessionId", "challenges");
        UUID sessionId = UUID.fromString(generated.required("sessionId").asString());
        JsonNode created = generated.required("challenges");
        assertThat(created.size()).isEqualTo(3);
        List<UUID> createdIds = new ArrayList<>();
        for (JsonNode item : created) {
            assertThat(item.propertyNames()).containsExactlyInAnyOrder(
                "id", "characterId", "sourceSessionId", "title", "triggerCue", "status", "createdAt", "updatedAt");
            createdIds.add(UUID.fromString(item.required("id").asString()));
            assertThat(item.required("characterId").asString()).isEqualTo(character.toString());
            assertThat(item.required("sourceSessionId").asString()).isEqualTo(sessionId.toString());
            assertThat(item.required("status").asString()).isEqualTo("ACTIVE");
        }
        Map<String, JsonNode> byTitle = new java.util.HashMap<>();
        created.forEach(item -> byTitle.put(item.required("title").asString(), item));
        assertThat(byTitle.keySet()).containsExactlyInAnyOrder("Мирный жест", "Тень сомнения", "Голос архива");
        assertThat(byTitle.get("Мирный жест").required("triggerCue").asString()).isEqualTo("Когда звучит клятва");

        JsonNode session = get(owner, base + "/prep-sessions/" + sessionId, 200);
        assertThat(session.required("mode").asString()).isEqualTo("CHALLENGES");
        assertThat(session.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(session.required("promptVersion").asString()).isEqualTo(PROMPT_VERSION);
        assertThat(session.required("attachedLoreIds").valueStream().map(JsonNode::asString).toList())
            .containsExactly(pinned.toString());
        assertThat(session.required("transcript").required("turns").size()).isZero();
        assertThat(session.required("coachFeedback").isNull()).isTrue();
        assertThat(session.required("completedAt").isNull()).isFalse();
        assertThat(session.required("sessionAnchors").required("anchors").isEmpty()).isTrue();

        JsonNode page = get(owner, base + "/challenges", 200);
        assertThat(page.required("total").intValue()).isEqualTo(3);
        assertThat(page.required("page").intValue()).isZero();
        assertThat(page.required("size").intValue()).isEqualTo(20);
        JsonNode items = page.required("items");
        assertThat(items.size()).isEqualTo(3);
        assertSortedChallenges(items);
        assertThat(ids(items)).containsExactlyInAnyOrderElementsOf(
            createdIds.stream().map(UUID::toString).toList());

        assertThat(get(owner, base + "/challenges?status=ACTIVE", 200).required("total").intValue()).isEqualTo(3);
        assertThat(get(owner, base + "/challenges?status=COMPLETED", 200).required("total").intValue()).isZero();
        JsonNode pageTwo = get(owner, base + "/challenges?size=2&page=1", 200);
        assertThat(pageTwo.required("total").intValue()).isEqualTo(3);
        assertThat(pageTwo.required("items").size()).isEqualTo(1);
        assertThat(get(owner, base + "/challenges?page=2147483647&size=100", 200)
            .required("items").isEmpty()).isTrue();

        JsonNode cheatSheet = get(owner, base + "/cheat-sheet", 200);
        JsonNode active = cheatSheet.required("activeChallenges");
        assertThat(active.size()).isEqualTo(3);
        assertThat(ids(active)).containsExactlyInAnyOrderElementsOf(createdIds.stream().map(UUID::toString).toList());
        assertSortedChallenges(active);

        List<AiUsageLedgerRecord> ledger = ledgerRows(owner, OP);
        assertThat(ledger).hasSize(1);
        AiUsageLedgerRecord row = ledger.getFirst();
        assertThat(row.getStatus()).isEqualTo("SUCCESS");
        assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
        assertThat(row.getModel()).isEqualTo(MODEL);
        assertThat(row.getPromptVersion()).isEqualTo(PROMPT_VERSION);
        assertThat(row.getInputTokens()).isEqualTo(150);
        assertThat(row.getOutputTokens()).isEqualTo(40);
        assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
        JsonNode metadata = metadata(row);
        assertThat(metadata.propertyNames()).containsExactlyInAnyOrder("schema_version", "character_id");
        assertThat(metadata.required("schema_version").asInt()).isOne();
        assertThat(metadata.required("character_id").asString()).isEqualTo(character.toString());

        List<GeminiStubServer.Request> requests = generateRequests();
        assertThat(requests).hasSize(1);
        GeminiStubServer.Request request = requests.getFirst();
        assertThat(request.model()).isEqualTo(MODEL);
        assertThat(request.responseMimeType()).isEqualTo("application/json");
        JsonNode schema = request.responseJsonSchema();
        assertThat(schema.required("required").valueStream().map(JsonNode::asString).toList())
            .containsExactly("challenges");
        JsonNode itemsSchema = schema.at("/properties/challenges");
        assertThat(itemsSchema.required("minItems").intValue()).isEqualTo(3);
        assertThat(itemsSchema.required("maxItems").intValue()).isEqualTo(5);
        assertThat(request.systemInstruction()).contains("challenges_v1", "### Core Identity",
            "### Lore: Архив", "Архив хранит клятву стражи.");
        assertThat(request.userMessage()).isNotBlank();

        UUID firstId = createdIds.getFirst();
        String firstPath = base + "/challenges/" + firstId;
        JsonNode updated = put(owner, firstPath, Map.of("status", "COMPLETED"), 200);
        assertThat(updated.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(updated.required("sourceSessionId").asString()).isEqualTo(sessionId.toString());
        assertThat(get(owner, base + "/challenges?status=COMPLETED", 200).required("total").intValue()).isEqualTo(1);
        assertThat(get(owner, base + "/challenges?status=ACTIVE", 200).required("total").intValue()).isEqualTo(2);
        JsonNode afterComplete = get(owner, base + "/cheat-sheet", 200).required("activeChallenges");
        assertThat(afterComplete.size()).isEqualTo(2);
        assertThat(ids(afterComplete)).doesNotContain(firstId.toString());

        JsonNode skipped = put(owner, firstPath, Map.of("status", "SKIPPED"), 200);
        assertThat(skipped.required("status").asString()).isEqualTo("SKIPPED");
        assertThat(get(owner, base + "/challenges?status=SKIPPED", 200).required("total").intValue()).isEqualTo(1);

        for (Object invalidBody : List.of(
            Map.of("status", "DONE"),
            Map.of("status", "completed"),
            Map.of("status", 1),
            Map.of(),
            Map.of("status", java.util.Collections.singletonMap("x", 1)),
            Map.of("status", "ACTIVE", "extra", true),
            "{"
        )) {
            put(owner, firstPath, invalidBody, 400);
        }
        assertThat(get(owner, base + "/challenges?status=SKIPPED", 200).required("total").intValue()).isEqualTo(1);

        UUID secondCharacter = createCharacter(owner, campaign);
        put(owner, characterBase(campaign, secondCharacter) + "/challenges/" + firstId,
            Map.of("status", "ACTIVE"), 404);
        put(owner, base + "/challenges/" + UUID.randomUUID(), Map.of("status", "ACTIVE"), 404);
        Session other = devLogin("stage3_challenges_other");
        UUID otherCampaign = createCampaign(other, "Hollowmere");
        UUID otherCharacter = createCharacter(other, otherCampaign);
        put(other, characterBase(otherCampaign, otherCharacter) + "/challenges/" + firstId,
            Map.of("status", "ACTIVE"), 404);
        get(other, base + "/challenges", 404);
        get(other, base + "/cheat-sheet", 404);
        assertThat(get(owner, base + "/challenges?status=SKIPPED", 200).required("total").intValue()).isEqualTo(1);
        assertThat(generateRequests()).hasSize(1);
    }

    @Test
    void rejectsInvalidGeneratedChallengesAndProviderErrorsWithoutPartialWrites() throws Exception {
        Session owner = devLogin("stage3_challenges_owner2");
        Session other = devLogin("stage3_challenges_other2");
        UUID campaign = createCampaign(owner, "Emberhold");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);
        String path = base + "/challenges/generate";

        List<String> invalidResponses = List.of(
            "{\"challenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"},{\"title\":\"2\",\"triggerCue\":\"y\"}]}",
            "{\"challenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"},{\"title\":\"  \",\"triggerCue\":\"y\"},{\"title\":\"3\",\"triggerCue\":\"z\"}]}",
            "{",
            "{\"challenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"},{\"title\":\"2\",\"triggerCue\":\"y\"},{\"title\":\"3\",\"triggerCue\":\"z\"},{\"title\":\"4\",\"triggerCue\":\"w\"},{\"title\":\"5\",\"triggerCue\":\"v\"},{\"title\":\"6\",\"triggerCue\":\"u\"}]}"
        );
        for (String response : invalidResponses) {
            GEMINI.respondWithText(response);
            JsonNode problem = post(owner, path, null, 502);
            assertThat(problem.required("detail").asString()).isEqualTo("AI generation failed");
        }
        GEMINI.respondWithError(500);
        post(owner, path, null, 502);

        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isZero();
        assertThat(get(owner, base + "/challenges", 200).required("total").intValue()).isZero();
        assertThat(get(owner, base + "/cheat-sheet", 200).required("activeChallenges").isEmpty()).isTrue();
        List<AiUsageLedgerRecord> failedRows = ledgerRows(owner, OP);
        assertThat(failedRows).hasSize(5);
        for (AiUsageLedgerRecord row : failedRows) {
            assertThat(row.getStatus()).isEqualTo("ERROR");
            assertThat(row.getPrepSessionId()).isNull();
            assertThat(row.getModel()).isEqualTo(MODEL);
            assertThat(row.getPromptVersion()).isEqualTo(PROMPT_VERSION);
            assertThat(row.getInputTokens()).isZero();
            assertThat(row.getOutputTokens()).isZero();
            assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
            JsonNode metadata = metadata(row);
            assertThat(metadata.propertyNames()).containsExactlyInAnyOrder("schema_version", "character_id");
            assertThat(metadata.required("schema_version").asInt()).isOne();
            assertThat(metadata.required("character_id").asString()).isEqualTo(character.toString());
        }
        assertThat(generateRequests()).hasSize(5);

        String fiveChallenges = """
            {"challenges":[
              {"title":"Один","triggerCue":"Условие 1"},
              {"title":"Два","triggerCue":"Условие 2"},
              {"title":"Три","triggerCue":"Условие 3"},
              {"title":"Четыре","triggerCue":"Условие 4"},
              {"title":"Пять","triggerCue":"Условие 5"}
            ]}
            """;
        GEMINI.respondWithText(fiveChallenges, 200, 70);
        JsonNode generated = post(owner, path, null, 201);
        UUID sessionId = UUID.fromString(generated.required("sessionId").asString());
        assertThat(generated.required("challenges").size()).isEqualTo(5);
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(1);
        assertThat(get(owner, base + "/challenges", 200).required("total").intValue()).isEqualTo(5);
        List<AiUsageLedgerRecord> allRows = ledgerRows(owner, OP);
        assertThat(allRows).hasSize(6);
        assertThat(allRows.stream().filter(row -> "SUCCESS".equals(row.getStatus())).toList())
            .singleElement()
            .satisfies(row -> {
                assertThat(row.getPrepSessionId()).isEqualTo(sessionId);
                assertThat(row.getInputTokens()).isEqualTo(200);
                assertThat(row.getOutputTokens()).isEqualTo(70);
            });

        post(other, path, null, 404);
        post(owner, characterBase(campaign, UUID.randomUUID()) + "/challenges/generate", null, 404);
        post(owner, characterBase(UUID.randomUUID(), character) + "/challenges/generate", null, 404);
        assertThat(generateRequests()).hasSize(6);
        assertThat(ledgerRows(other, OP)).isEmpty();
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(1);
        assertThat(get(owner, base + "/challenges", 200).required("total").intValue()).isEqualTo(5);
    }

    private static List<String> ids(JsonNode items) {
        List<String> ids = new ArrayList<>();
        items.forEach(item -> ids.add(item.required("id").asString()));
        return ids;
    }

    private static void assertSortedChallenges(JsonNode items) {
        List<JsonNode> list = new ArrayList<>();
        items.forEach(list::add);
        for (int i = 1; i < list.size(); i++) {
            var previousCreated = java.time.OffsetDateTime.parse(list.get(i - 1).required("createdAt").asString());
            var currentCreated = java.time.OffsetDateTime.parse(list.get(i).required("createdAt").asString());
            assertThat(previousCreated).isAfterOrEqualTo(currentCreated);
            if (previousCreated.isEqual(currentCreated)) {
                assertThat(list.get(i - 1).required("id").asString().compareTo(list.get(i).required("id").asString()))
                    .isLessThanOrEqualTo(0);
            }
        }
    }
}
