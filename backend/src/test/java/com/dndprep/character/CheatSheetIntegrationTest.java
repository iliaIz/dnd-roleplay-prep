package com.dndprep.character;

import static com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries.LORE_ENTRIES;
import static com.dndprep.shared.jooq.generated.character.tables.Characters.CHARACTERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.table;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DirtiesContext
class CheatSheetIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final String CAMPAIGNS = "/api/v1/campaigns";
    private static final String CHARACTER_CREATE = """
        {
          "name":"  Alden  ",
          "archetype":"  Chronicler  ",
          "coreIdentity":{"schemaVersion":1,"goal":"Keep the oath","wound":"Lost archive",
            "principles":["Truth","Mercy"],"fears":["Ash"],"antiPatterns":["Bragging"]},
          "voiceProfile":{"schemaVersion":1,"pace":"Measured",
            "favoritePhrases":["Let us recall"],"verbalTics":["Indeed"],"physicalHabits":["Taps ring"]},
          "sessionState":{"schemaVersion":1,"emotionalTone":"Resolved","activeHooks":["Lantern","Seal"]}
        }
        """;

    @Autowired private DSLContext dsl;
    @Autowired private JsonMapper mapper;

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.gemini.base-url", GEMINI::baseUrl);
        registry.add("app.gemini.api-key", () -> "test-dummy-key");
    }

    @AfterAll
    static void stopStub() {
        GEMINI.close();
    }

    @AfterEach
    void noGeminiCalls() {
        assertThat(GEMINI.requestCount()).isZero();
    }

    @Test
    void composesFullCharacterCampaignSummaryAllPinnedLoreInOrderAndEmptyChallenges() {
        var owner = devLogin("cheat_owner");
        var other = devLogin("cheat_other");
        var campaign = createCampaign(owner, Map.of(
            "title", "Frostspire",
            "tone", "Bleak wonder",
            "worldLaws", Map.of(
                "schemaVersion", 1,
                "laws", List.of("Iron rusts in moonlight"),
                "taboos", List.of("Never name the drowned king"),
                "atmosphere", "Salt wind and cold lanterns"
            )
        ));
        UUID campaignId = id(campaign);
        var otherOwnedCampaign = createCampaign(owner, Map.of("title", "Emberhold"));
        var foreignCampaign = createCampaign(other, Map.of("title", "Hollowmere"));

        var character = createCharacter(owner, campaignId);
        UUID characterId = id(character);

        var newest = createLore(owner, campaignId, Map.of(
            "entryType", "NPC", "title", "Warden", "content", "Guards the beacon",
            "tags", List.of("North", "Watch"), "pinned", true));
        var middle = createLore(owner, campaignId, Map.of(
            "entryType", "SECRET", "title", "Rift", "content", "Beneath the hall",
            "tags", List.of("Arcane"), "pinned", true));
        var tiedFirst = createLore(owner, campaignId, Map.of(
            "entryType", "LOCATION", "title", "Pier", "content", "Broken timbers",
            "tags", List.of("Harbor"), "pinned", true));
        var tiedSecond = createLore(owner, campaignId, Map.of(
            "entryType", "FACTION", "title", "Bellkeepers", "content", "Silent monks",
            "tags", List.of("Order"), "pinned", true));
        createLore(owner, campaignId, Map.of(
            "entryType", "EVENT", "title", "Unpinned feast", "content", "Ignored", "pinned", false));
        createLore(owner, id(otherOwnedCampaign), Map.of(
            "entryType", "NPC", "title", "Other campaign pinned", "pinned", true));
        createLore(other, id(foreignCampaign), Map.of(
            "entryType", "NPC", "title", "Foreign pinned", "pinned", true));

        // Add 18 more pinned entries so total pinned count exceeds the default page size (20).
        var bulkIds = new java.util.ArrayList<UUID>();
        for (int i = 0; i < 18; i++) {
            var entry = createLore(owner, campaignId, Map.of(
                "entryType", "EVENT", "title", "Chronicle " + i, "content", "Note " + i, "pinned", true));
            bulkIds.add(id(entry));
        }
        bulkIds.sort(Comparator.comparing(UUID::toString));

        setLoreUpdatedAt(List.of(id(newest)), OffsetDateTime.parse("2026-06-01T12:00:00Z"));
        setLoreUpdatedAt(List.of(id(middle)), OffsetDateTime.parse("2026-05-01T12:00:00Z"));
        setLoreUpdatedAt(List.of(id(tiedFirst), id(tiedSecond)), OffsetDateTime.parse("2026-04-01T12:00:00Z"));
        setLoreUpdatedAt(bulkIds, OffsetDateTime.parse("2026-03-01T12:00:00Z"));

        var expectedPinnedIds = new java.util.ArrayList<String>();
        expectedPinnedIds.add(newest.required("id").asString());
        expectedPinnedIds.add(middle.required("id").asString());
        expectedPinnedIds.addAll(List.of(tiedFirst.required("id").asString(), tiedSecond.required("id").asString())
            .stream().sorted().toList());
        expectedPinnedIds.addAll(bulkIds.stream().map(UUID::toString).toList());

        int publicationsBefore = eventPublicationCount();
        var sheet = json(owner, GET, cheatSheetPath(campaignId, characterId)).retrieve().body(JsonNode.class);
        assertThat(eventPublicationCount()).isEqualTo(publicationsBefore);

        assertThat(sheet.propertyNames()).containsExactlyInAnyOrder(
            "character", "campaign", "pinnedLore", "activeChallenges");
        assertThat(sheet.required("character")).isEqualTo(character);
        assertThat(sheet.required("character").has("ownerId")).isFalse();
        assertThat(sheet.required("character").propertyNames()).contains(
            "id", "campaignId", "name", "archetype", "coreIdentity", "voiceProfile",
            "sessionState", "version", "createdAt", "updatedAt");

        var summary = sheet.required("campaign");
        assertThat(summary.propertyNames()).containsExactlyInAnyOrder("id", "title", "tone", "worldLaws");
        assertThat(summary.required("id")).isEqualTo(campaign.required("id"));
        assertThat(summary.required("title")).isEqualTo(campaign.required("title"));
        assertThat(summary.required("tone")).isEqualTo(campaign.required("tone"));
        assertThat(summary.required("worldLaws")).isEqualTo(campaign.required("worldLaws"));

        var pinnedLore = sheet.required("pinnedLore");
        assertThat(pinnedLore.size()).isEqualTo(22);
        var actualPinnedIds = pinnedLore.valueStream().map(item -> item.required("id").asString()).toList();
        assertThat(actualPinnedIds).isEqualTo(expectedPinnedIds);
        for (JsonNode entry : pinnedLore) {
            assertThat(entry.required("pinned").asBoolean()).isTrue();
            assertThat(entry.required("campaignId").asString()).isEqualTo(campaignId.toString());
            assertThat(entry.propertyNames()).containsExactlyInAnyOrder(
                "id", "campaignId", "entryType", "title", "content", "tags",
                "pinned", "version", "createdAt", "updatedAt");
        }
        var reloadedNewest = json(owner, GET, CAMPAIGNS + "/" + campaignId + "/lore/" + id(newest))
            .retrieve().body(JsonNode.class);
        assertThat(pinnedLore.get(0)).isEqualTo(reloadedNewest);

        assertThat(sheet.required("activeChallenges").isArray()).isTrue();
        assertThat(sheet.required("activeChallenges").isEmpty()).isTrue();
    }

    @Test
    void returnsIndistinguishable404ForForeignMissingAndMismatchedPairsAndIsolatesUsers() {
        var alice = devLogin("cheat_alice");
        var bob = devLogin("cheat_bob");

        UUID aliceCampaignA = id(createCampaign(alice, Map.of("title", "Alice A")));
        UUID aliceCampaignB = id(createCampaign(alice, Map.of("title", "Alice B")));
        UUID bobCampaign = id(createCampaign(bob, Map.of("title", "Bob C")));

        UUID aliceCharA = id(createCharacter(alice, aliceCampaignA));
        UUID aliceCharB = id(createCharacter(alice, aliceCampaignB));
        UUID bobChar = id(createCharacter(bob, bobCampaign));

        createLore(alice, aliceCampaignA, Map.of("entryType", "NPC", "title", "Alice Lore", "pinned", true));
        createLore(bob, bobCampaign, Map.of("entryType", "NPC", "title", "Bob Lore", "pinned", true));

        // Each user reads only their own campaign + character cheat sheet.
        var aliceSheet = json(alice, GET, cheatSheetPath(aliceCampaignA, aliceCharA)).retrieve().body(JsonNode.class);
        var bobSheet = json(bob, GET, cheatSheetPath(bobCampaign, bobChar)).retrieve().body(JsonNode.class);
        assertThat(aliceSheet.at("/pinnedLore/0/title").asString()).isEqualTo("Alice Lore");
        assertThat(bobSheet.at("/pinnedLore/0/title").asString()).isEqualTo("Bob Lore");

        int publicationsBefore = eventPublicationCount();
        var hiddenRequests = List.of(
            json(alice, GET, cheatSheetPath(aliceCampaignA, UUID.randomUUID())),
            json(alice, GET, cheatSheetPath(UUID.randomUUID(), aliceCharA)),
            json(alice, GET, cheatSheetPath(aliceCampaignA, aliceCharB)),
            json(alice, GET, cheatSheetPath(aliceCampaignB, aliceCharA)),
            json(alice, GET, cheatSheetPath(bobCampaign, bobChar)),
            json(alice, GET, cheatSheetPath(bobCampaign, aliceCharA)),
            json(alice, GET, cheatSheetPath(aliceCampaignA, bobChar)),
            json(bob, GET, cheatSheetPath(aliceCampaignA, aliceCharA))
        );

        JsonNode reference = null;
        for (var request : hiddenRequests) {
            var body = problem(request, 404);
            assertThat(body.has("currentVersion")).isFalse();
            if (reference == null) {
                reference = body;
            } else {
                assertThat(body.required("title")).isEqualTo(reference.required("title"));
                assertThat(body.required("detail")).isEqualTo(reference.required("detail"));
            }
        }

        // V1 has independent foreign keys. A mismatched owner row must remain invisible to both users.
        dsl.update(CHARACTERS).set(CHARACTERS.OWNER_ID, bob.userId())
            .where(CHARACTERS.ID.eq(aliceCharA)).execute();
        assertThat(problem(json(alice, GET, cheatSheetPath(aliceCampaignA, aliceCharA)), 404).required("detail"))
            .isEqualTo(reference.required("detail"));
        assertThat(problem(json(bob, GET, cheatSheetPath(aliceCampaignA, aliceCharA)), 404).required("detail"))
            .isEqualTo(reference.required("detail"));

        assertThat(eventPublicationCount()).isEqualTo(publicationsBefore);
    }

    @Test
    void requiresAuthentication() {
        problem(http.get().uri(cheatSheetPath(UUID.randomUUID(), UUID.randomUUID())), 401);
    }

    @Test
    void publishesCheatSheetAndRoleplayChallengeOpenApiSchemas() {
        var doc = http.get().uri("/api/v1/openapi.json").retrieve().body(JsonNode.class);
        var op = doc.at("/paths/~1api~1v1~1campaigns~1{campaignId}~1characters~1{characterId}~1cheat-sheet/get");
        assertThat(op.required("operationId").asString()).isEqualTo("getCheatSheet");
        assertThat(op.required("tags")).isEqualTo(mapper.readTree("""
            ["Cheat Sheet"]
            """));
        assertThat(op.required("security")).isEqualTo(mapper.readTree("""
            [{"sessionCookie":[]}]
            """));
        assertThat(op.required("responses").propertyNames()).containsExactlyInAnyOrder("200", "401", "404");

        var schemas = doc.at("/components/schemas");
        var cheatSheet = schemas.required("CheatSheet");
        assertThat(cheatSheet.required("required").valueStream().map(JsonNode::asString).toList())
            .containsExactlyInAnyOrder("character", "campaign", "pinnedLore", "activeChallenges");
        assertThat(cheatSheet.at("/properties/character/$ref").asString()).isEqualTo("#/components/schemas/Character");
        assertThat(cheatSheet.at("/properties/pinnedLore/items/$ref").asString())
            .isEqualTo("#/components/schemas/LoreEntry");
        assertThat(cheatSheet.at("/properties/activeChallenges/items/$ref").asString())
            .isEqualTo("#/components/schemas/RoleplayChallenge");

        var challenge = schemas.required("RoleplayChallenge");
        assertThat(challenge.required("required").valueStream().map(JsonNode::asString).toList())
            .containsExactlyInAnyOrder("id", "characterId", "title", "triggerCue", "status", "createdAt", "updatedAt");
        assertThat(challenge.at("/properties/status/enum")).isEqualTo(mapper.readTree("""
            ["ACTIVE","COMPLETED","SKIPPED"]
            """));
    }

    private JsonNode createCampaign(Session user, Map<String, Object> body) {
        var entity = json(user, POST, CAMPAIGNS).body(body).retrieve().toEntity(JsonNode.class);
        assertThat(entity.getStatusCode().value()).isEqualTo(201);
        return entity.getBody();
    }

    private JsonNode createCharacter(Session user, UUID campaignId) {
        var entity = json(user, POST, CAMPAIGNS + "/" + campaignId + "/characters")
            .body(CHARACTER_CREATE).retrieve().toEntity(JsonNode.class);
        assertThat(entity.getStatusCode().value()).isEqualTo(201);
        return entity.getBody();
    }

    private JsonNode createLore(Session user, UUID campaignId, Map<String, Object> body) {
        var entity = json(user, POST, CAMPAIGNS + "/" + campaignId + "/lore")
            .body(body).retrieve().toEntity(JsonNode.class);
        assertThat(entity.getStatusCode().value()).isEqualTo(201);
        return entity.getBody();
    }

    private void setLoreUpdatedAt(List<UUID> ids, OffsetDateTime timestamp) {
        dsl.update(LORE_ENTRIES).set(LORE_ENTRIES.UPDATED_AT, timestamp)
            .where(LORE_ENTRIES.ID.in(ids)).execute();
    }

    private int eventPublicationCount() {
        return dsl.fetchCount(table(name("public", "event_publication")));
    }

    private static String cheatSheetPath(UUID campaignId, UUID characterId) {
        return CAMPAIGNS + "/" + campaignId + "/characters/" + characterId + "/cheat-sheet";
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.required("id").asString());
    }

    private JsonNode problem(RestClient.RequestHeadersSpec<?> request, int status) {
        return request.exchange((sent, response) -> {
            assertThat(response.getStatusCode().value()).as("%s %s", sent.getMethod(), sent.getURI()).isEqualTo(status);
            assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
            var body = mapper.readTree(response.getBody());
            assertThat(body.required("status").asInt()).isEqualTo(status);
            return body;
        });
    }
}
