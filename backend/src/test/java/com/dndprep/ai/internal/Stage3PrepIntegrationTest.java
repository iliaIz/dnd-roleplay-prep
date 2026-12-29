package com.dndprep.ai.internal;

import static com.dndprep.shared.jooq.generated.prep.tables.PrepSessions.PREP_SESSIONS;
import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.prep.RoleplayChallengeStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = "test.stage3.context=prep")
class Stage3PrepIntegrationTest extends AbstractStage3KeyedIntegrationTest {

    @Test
    void createsReplacesListsAndValidatesLiveSceneSessions() throws Exception {
        Session owner = devLogin("stage3_prep_owner");
        Session other = devLogin("stage3_prep_other");
        UUID campaign = createCampaign(owner, "Frostspire");
        UUID character = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        JsonNode created = createLiveScene(owner, campaign, character, fixtureTurns());
        UUID firstId = UUID.fromString(created.required("id").asString());
        assertThat(created.propertyNames()).containsExactlyInAnyOrder(
            "id", "characterId", "mode", "status", "promptVersion", "attachedLoreIds", "transcript",
            "coachFeedback", "sessionAnchors", "startedAt", "completedAt", "createdAt", "updatedAt");
        assertThat(created.required("mode").asString()).isEqualTo("LIVE_SCENE");
        assertThat(created.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(created.required("promptVersion").asString()).isEqualTo("post_scene_director_v1");
        assertThat(created.required("attachedLoreIds").isEmpty()).isTrue();
        assertThat(created.required("coachFeedback").isNull()).isTrue();
        assertThat(created.required("completedAt").isNull()).isTrue();
        assertThat(created.required("transcript").required("schemaVersion").asInt()).isOne();
        assertThat(created.required("transcript").required("turns").size()).isEqualTo(4);

        JsonNode page = get(owner, base + "/prep-sessions", 200);
        assertThat(page.required("total").intValue()).isEqualTo(1);
        assertThat(page.required("items").size()).isEqualTo(1);
        assertThat(page.required("items").get(0).required("id").asString()).isEqualTo(firstId.toString());

        JsonNode replaced = put(owner, base + "/prep-sessions/" + firstId + "/transcript",
            Map.of("turns", turns("PLAYER", "Новая реплика", "DIRECTOR", "Ответ")), 200);
        assertThat(replaced.required("id").asString()).isEqualTo(firstId.toString());
        assertThat(replaced.required("status").asString()).isEqualTo("ACTIVE");
        assertThat(replaced.required("transcript").required("turns").size()).isEqualTo(2);
        assertThat(replaced.required("transcript").required("turns").get(0).required("content").asString())
            .isEqualTo("Новая реплика");
        assertThat(replaced.required("createdAt").asString()).isEqualTo(created.required("createdAt").asString());

        List<Map<String, Object>> tooManyTurns = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            tooManyTurns.add(Map.of("role", "PLAYER", "content", "x"));
        }
        List<Object> invalidBodies = List.of(
            Map.of(),
            Map.of("turns", List.of()),
            Map.of("turns", turns("PLAYER", "   ")),
            Map.of("turns", turns("NARRATOR", "x")),
            Map.of("turns", turns("PLAYER", "x"), "extra", 1),
            Map.of("turns", List.of(Map.of("role", "PLAYER", "content", "x", "extra", 1))),
            Map.of("turns", Collections.singletonList(null)),
            Map.of("turns", List.of(Map.of("role", "PLAYER", "content", 42))),
            Map.of("turns", turns("PLAYER", "x".repeat(4001))),
            Map.of("turns", tooManyTurns),
            "{"
        );
        for (Object invalid : invalidBodies) {
            post(owner, base + "/prep-sessions/live-scene", invalid, 400);
            put(owner, base + "/prep-sessions/" + firstId + "/transcript", invalid, 400);
        }
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(1);
        JsonNode unchanged = get(owner, base + "/prep-sessions/" + firstId, 200);
        assertThat(unchanged.required("transcript").required("turns").size()).isEqualTo(2);

        http.get().uri(base + "/prep-sessions").exchange((request, response) -> {
            assertThat(response.getStatusCode().value()).isEqualTo(401);
            return null;
        });
        http.get().uri(base + "/prep-sessions/" + firstId).exchange((request, response) -> {
            assertThat(response.getStatusCode().value()).isEqualTo(401);
            return null;
        });
        http.post().uri(base + "/prep-sessions/live-scene")
            .cookie("DNDPREP_SESSION", owner.sessionCookie())
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body("{\"turns\":[{\"role\":\"PLAYER\",\"content\":\"x\"}]}")
            .exchange((request, response) -> {
                assertThat(response.getStatusCode().value()).isEqualTo(403);
                return null;
            });

        post(other, base + "/prep-sessions/live-scene", Map.of("turns", turns("PLAYER", "Чужая")), 404);
        get(other, base + "/prep-sessions", 404);
        get(other, base + "/prep-sessions/" + firstId, 404);
        put(other, base + "/prep-sessions/" + firstId + "/transcript",
            Map.of("turns", turns("PLAYER", "Чужая правка")), 404);
        post(owner, characterBase(UUID.randomUUID(), character) + "/prep-sessions/live-scene",
            Map.of("turns", turns("PLAYER", "x")), 404);
        post(owner, characterBase(campaign, UUID.randomUUID()) + "/prep-sessions/live-scene",
            Map.of("turns", turns("PLAYER", "x")), 404);
        get(owner, characterBase(campaign, UUID.randomUUID()) + "/prep-sessions/" + firstId, 404);

        UUID secondId = UUID.fromString(createLiveScene(owner, campaign, character, turns("PLAYER", "Вторая"))
            .required("id").asString());
        UUID thirdId = UUID.fromString(createLiveScene(owner, campaign, character, turns("PLAYER", "Третья"))
            .required("id").asString());
        dsl.update(PREP_SESSIONS).set(PREP_SESSIONS.CREATED_AT, timestamp("2026-01-01T00:00:00Z"))
            .where(PREP_SESSIONS.ID.eq(firstId)).execute();
        dsl.update(PREP_SESSIONS).set(PREP_SESSIONS.CREATED_AT, timestamp("2026-03-01T00:00:00Z"))
            .where(PREP_SESSIONS.ID.in(secondId, thirdId)).execute();
        List<String> tied = new ArrayList<>(List.of(secondId.toString(), thirdId.toString()));
        Collections.sort(tied);
        List<String> expectedOrder = new ArrayList<>(tied);
        expectedOrder.add(firstId.toString());

        JsonNode firstPage = get(owner, base + "/prep-sessions?size=2&page=0", 200);
        assertThat(firstPage.required("total").intValue()).isEqualTo(3);
        assertThat(firstPage.required("page").intValue()).isZero();
        assertThat(firstPage.required("size").intValue()).isEqualTo(2);
        assertThat(ids(firstPage.required("items"))).containsExactlyElementsOf(expectedOrder.subList(0, 2));
        JsonNode secondPage = get(owner, base + "/prep-sessions?size=2&page=1", 200);
        assertThat(ids(secondPage.required("items"))).containsExactly(expectedOrder.get(2));
        JsonNode beyond = get(owner, base + "/prep-sessions?page=2147483647&size=100", 200);
        assertThat(beyond.required("items").isEmpty()).isTrue();
        assertThat(beyond.required("total").intValue()).isEqualTo(3);

        UUID secondCharacter = createCharacter(owner, campaign);
        createLiveScene(owner, campaign, secondCharacter, turns("PLAYER", "Другой персонаж"));
        assertThat(get(owner, characterBase(campaign, secondCharacter) + "/prep-sessions", 200)
            .required("total").intValue()).isEqualTo(1);
        assertThat(get(owner, base + "/prep-sessions", 200).required("total").intValue()).isEqualTo(3);
        assertThat(get(owner, base + "/prep-sessions/" + firstId, 200).required("transcript")
            .required("turns").size()).isEqualTo(2);

        for (String query : List.of("page=-1", "size=0", "size=101", "size=x", "page=x")) {
            JsonNode problem = get(owner, base + "/prep-sessions?" + query, 400);
            assertThat(problem.has("errors")).as(query).isTrue();
        }
    }

    @Test
    void listsAndUpdatesChallengesWithPaginationAndIsolation() throws Exception {
        Session owner = devLogin("stage3_prep_owner2");
        Session other = devLogin("stage3_prep_other2");
        UUID campaign = createCampaign(owner, "Emberhold");
        UUID character = createCharacter(owner, campaign);
        UUID secondCharacter = createCharacter(owner, campaign);
        String base = characterBase(campaign, character);

        UUID activeNewest = insertChallenge(character, "Новыйactive", RoleplayChallengeStatus.ACTIVE,
            timestamp("2026-06-01T00:00:00Z"), timestamp("2026-06-01T00:00:00Z"));
        UUID completedTie = insertChallenge(character, "Completed tie", RoleplayChallengeStatus.COMPLETED,
            timestamp("2026-05-01T00:00:00Z"), timestamp("2026-05-01T00:00:00Z"));
        UUID activeTie = insertChallenge(character, "Active tie", RoleplayChallengeStatus.ACTIVE,
            timestamp("2026-05-01T00:00:00Z"), timestamp("2026-05-01T00:00:00Z"));
        UUID skippedOld = insertChallenge(character, "Skipped old", RoleplayChallengeStatus.SKIPPED,
            timestamp("2026-01-01T00:00:00Z"), timestamp("2026-01-01T00:00:00Z"));
        UUID secondCharChallenge = insertChallenge(secondCharacter, "Second char", RoleplayChallengeStatus.ACTIVE,
            timestamp("2026-07-01T00:00:00Z"), timestamp("2026-07-01T00:00:00Z"));
        UUID otherCampaign = createCampaign(other, "Hollowmere");
        UUID otherCharacter = createCharacter(other, otherCampaign);
        UUID otherChallenge = insertChallenge(otherCharacter, "Other", RoleplayChallengeStatus.ACTIVE,
            timestamp("2026-07-01T00:00:00Z"), timestamp("2026-07-01T00:00:00Z"));

        JsonNode page = get(owner, base + "/challenges", 200);
        assertThat(page.required("total").intValue()).isEqualTo(4);
        assertThat(page.required("items").size()).isEqualTo(4);
        JsonNode items = page.required("items");
        assertThat(items.get(0).propertyNames()).containsExactlyInAnyOrder(
            "id", "characterId", "sourceSessionId", "title", "triggerCue", "status", "createdAt", "updatedAt");
        assertThat(items.get(0).required("id").asString()).isEqualTo(activeNewest.toString());
        assertThat(items.get(0).required("sourceSessionId").isNull()).isTrue();
        assertThat(items.get(0).required("characterId").asString()).isEqualTo(character.toString());
        assertThat(items.get(0).required("triggerCue").asString()).isEqualTo("Крючок для Новыйactive");
        assertSortedChallenges(items);
        List<String> tied = new ArrayList<>(List.of(completedTie.toString(), activeTie.toString()));
        Collections.sort(tied);
        List<String> expectedIds = new ArrayList<>();
        expectedIds.add(activeNewest.toString());
        expectedIds.addAll(tied);
        expectedIds.add(skippedOld.toString());
        assertThat(ids(items)).containsExactlyElementsOf(expectedIds);

        assertThat(ids(get(owner, base + "/challenges?status=ACTIVE", 200).required("items")))
            .containsExactlyInAnyOrder(activeNewest.toString(), activeTie.toString());
        assertThat(get(owner, base + "/challenges?status=ACTIVE", 200).required("total").intValue()).isEqualTo(2);
        assertThat(ids(get(owner, base + "/challenges?status=COMPLETED", 200).required("items")))
            .containsExactly(completedTie.toString());
        assertThat(ids(get(owner, base + "/challenges?status=SKIPPED", 200).required("items")))
            .containsExactly(skippedOld.toString());
        JsonNode pageTwo = get(owner, base + "/challenges?size=2&page=1", 200);
        assertThat(pageTwo.required("total").intValue()).isEqualTo(4);
        assertThat(ids(pageTwo.required("items"))).containsExactlyElementsOf(expectedIds.subList(2, 4));
        JsonNode beyond = get(owner, base + "/challenges?page=2147483647&size=100", 200);
        assertThat(beyond.required("items").isEmpty()).isTrue();
        assertThat(beyond.required("total").intValue()).isEqualTo(4);

        for (String query : List.of("status=DONE", "page=-1", "size=0", "size=101", "size=x")) {
            JsonNode problem = get(owner, base + "/challenges?" + query, 400);
            assertThat(problem.has("errors")).as(query).isTrue();
        }

        JsonNode cheatBefore = get(owner, base + "/cheat-sheet", 200).required("activeChallenges");
        assertThat(ids(cheatBefore)).containsExactlyInAnyOrder(activeNewest.toString(), activeTie.toString());

        String activePath = base + "/challenges/" + activeNewest;
        JsonNode completed = put(owner, activePath, Map.of("status", "COMPLETED"), 200);
        assertThat(completed.required("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.required("sourceSessionId").isNull()).isTrue();
        assertThat(get(owner, base + "/challenges?status=COMPLETED", 200).required("total").intValue()).isEqualTo(2);
        assertThat(get(owner, base + "/challenges?status=ACTIVE", 200).required("total").intValue()).isEqualTo(1);
        assertThat(ids(get(owner, base + "/cheat-sheet", 200).required("activeChallenges")))
            .containsExactly(activeTie.toString());

        JsonNode skipped = put(owner, activePath, Map.of("status", "SKIPPED"), 200);
        assertThat(skipped.required("status").asString()).isEqualTo("SKIPPED");
        assertThat(get(owner, base + "/challenges?status=SKIPPED", 200).required("total").intValue()).isEqualTo(2);

        Map<String, Object> nullStatus = new HashMap<>();
        nullStatus.put("status", null);
        for (Object invalidBody : List.of(
            Map.of("status", "DONE"),
            Map.of("status", 1),
            Map.of(),
            nullStatus,
            Map.of("status", "ACTIVE", "extra", true),
            "{"
        )) {
            put(owner, activePath, invalidBody, 400);
        }
        assertThat(get(owner, base + "/challenges?status=SKIPPED", 200).required("total").intValue()).isEqualTo(2);

        put(owner, characterBase(campaign, secondCharacter) + "/challenges/" + activeNewest,
            Map.of("status", "ACTIVE"), 404);
        put(owner, characterBase(campaign, character) + "/challenges/" + secondCharChallenge,
            Map.of("status", "COMPLETED"), 404);
        put(owner, base + "/challenges/" + UUID.randomUUID(), Map.of("status", "ACTIVE"), 404);
        get(other, base + "/challenges", 404);
        put(other, base + "/challenges/" + activeNewest, Map.of("status", "ACTIVE"), 404);
        get(other, characterBase(otherCampaign, otherCharacter) + "/challenges", 200);
        assertThat(ids(get(other, characterBase(otherCampaign, otherCharacter) + "/challenges", 200)
            .required("items"))).containsExactly(otherChallenge.toString());
        assertThat(get(owner, base + "/challenges?status=SKIPPED", 200).required("total").intValue()).isEqualTo(2);

        http.get().uri(base + "/challenges").exchange((request, response) -> {
            assertThat(response.getStatusCode().value()).isEqualTo(401);
            return null;
        });
        http.put().uri(activePath)
            .cookie("DNDPREP_SESSION", owner.sessionCookie())
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .body("{\"status\":\"ACTIVE\"}")
            .exchange((request, response) -> {
                assertThat(response.getStatusCode().value()).isEqualTo(403);
                return null;
            });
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
