package com.dndprep.character;

import static com.dndprep.shared.jooq.generated.character.tables.Characters.CHARACTERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import com.dndprep.AbstractHttpIntegrationTest;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DirtiesContext
class CharacterIntegrationTest extends AbstractHttpIntegrationTest {

    private static final String CAMPAIGNS = "/api/v1/campaigns";
    private static final String CREATE = """
        {
          "name":"  Iris  ",
          "coreIdentity":{"schemaVersion":1,"goal":"Return","wound":"Exile",
            "principles":["Trust","","Trust"],"fears":["Snow"],"antiPatterns":["Lie"]},
          "voiceProfile":{"schemaVersion":1,"pace":"Slow",
            "favoritePhrases":["  Wait!  "],"verbalTics":["Hmm"],"physicalHabits":["Nods"]},
          "sessionState":{"schemaVersion":1,"emotionalTone":"Wary","activeHooks":["Key","Map"]}
        }
        """;
    private static final String UPDATE = CREATE.replace("\"name\":\"  Iris  \"",
        "\"name\":\"  Fern  \",\"archetype\":\"Scout\",\"version\":1")
        .replace("Return", "Escape").replace("Slow", "Quick").replace("Wary", "Glad");

    @Autowired DSLContext dsl;
    @Autowired JsonMapper mapper;

    @Test
    void roundTripsAllBlocksAndRejectsStaleWritesBeforeDeleting() {
        var owner = devLogin("character_crud");
        var second = devLogin("character_crud");
        String base = campaignCharacters(owner);
        var original = create(owner, base);
        String id = original.required("id").asString();
        String path = base + "/" + id;
        assertThat(original.required("name").asString()).isEqualTo("Iris");
        assertThat(original.required("archetype").asString()).isEmpty();
        assertThat(original.required("version").asInt()).isOne();
        assertThat(original.has("ownerId")).isFalse();
        assertThat(base).isEqualTo(CAMPAIGNS + "/" + original.required("campaignId").asString() + "/characters");
        assertBlocks(original, CREATE);
        assertThat(get(second, path)).isEqualTo(original);

        var updated = json(owner, PUT, path).body(UPDATE).retrieve().body(JsonNode.class);
        assertThat(updated.required("name").asString()).isEqualTo("Fern");
        assertThat(updated.required("archetype").asString()).isEqualTo("Scout");
        assertThat(updated.required("version").asInt()).isEqualTo(2);
        assertThat(updated.required("createdAt")).isEqualTo(original.required("createdAt"));
        assertThat(OffsetDateTime.parse(updated.required("updatedAt").asString()))
            .isAfter(OffsetDateTime.parse(original.required("updatedAt").asString()));
        assertBlocks(updated, UPDATE);

        var row = dsl.selectFrom(CHARACTERS).where(CHARACTERS.ID.eq(UUID.fromString(id))).fetchSingle();
        assertThat(row.getOwnerId()).isEqualTo(owner.userId());
        assertThat(mapper.readTree(row.getCoreIdentity().data())).isEqualTo(mapper.readTree("""
            {"schema_version":1,"goal":"Escape","wound":"Exile",
             "principles":["Trust","Trust"],"fears":["Snow"],"anti_patterns":["Lie"]}
            """));
        assertThat(mapper.readTree(row.getVoiceProfile().data())).isEqualTo(mapper.readTree("""
            {"schema_version":1,"pace":"Quick","favorite_phrases":["  Wait!  "],
             "verbal_tics":["Hmm"],"physical_habits":["Nods"]}
            """));
        assertThat(mapper.readTree(row.getSessionState().data())).isEqualTo(mapper.readTree("""
            {"schema_version":1,"emotional_tone":"Glad","active_hooks":["Key","Map"]}
            """));

        var conflict = problem(json(second, PUT, path).body(UPDATE.replace("Fern", "Stale")), 412);
        assertThat(conflict.required("currentVersion").asInt()).isEqualTo(2);
        assertThat(get(second, path)).isEqualTo(updated);
        var deleted = json(owner, DELETE, path).retrieve().toEntity(String.class);
        assertThat(deleted.getStatusCode().value()).isEqualTo(204);
        assertThat(deleted.getBody()).isNull();
        assertThat(get(owner, base).required("total").asInt()).isZero();
        problem(json(owner, GET, path), 404);
        problem(json(owner, DELETE, path), 404);
    }

    private void assertBlocks(JsonNode response, String request) {
        var expected = mapper.readTree(request.replace("\"Trust\",\"\",", "\"Trust\","));
        for (String key : List.of("coreIdentity", "voiceProfile", "sessionState")) {
            assertThat(response.required(key)).isEqualTo(expected.required(key));
        }
    }

    @Test
    void onlyOneConcurrentPutCanClaimTheSameVersion() throws Exception {
        var owner = devLogin("character_concurrent");
        String base = campaignCharacters(owner);
        String path = base + "/" + create(owner, base).required("id").asString();
        var writes = List.of("West", "East").stream().map(name ->
            CompletableFuture.supplyAsync(() -> json(owner, PUT, path)
                .body(UPDATE.replace("Fern", name))
                .exchange((request, response) -> response.getStatusCode().value()))
        ).toList();
        assertThat(List.of(writes.getFirst().get(10, TimeUnit.SECONDS), writes.getLast().get(10, TimeUnit.SECONDS)))
            .containsExactlyInAnyOrder(200, 412);
        assertThat(get(owner, path).required("version").asInt()).isEqualTo(2);
    }

    @Test
    void enforcesBothOwnersAndCampaignMembershipWithoutLeakingVersions() {
        var owner = devLogin("character_private");
        var other = devLogin("character_other");
        String base = campaignCharacters(owner);
        String id = create(owner, base).required("id").asString();
        String path = base + "/" + id;
        String otherBase = campaignCharacters(other);
        for (String inaccessible : List.of(base, CAMPAIGNS + "/" + UUID.randomUUID() + "/characters")) {
            problem(json(other, GET, inaccessible), 404);
            problem(json(other, POST, inaccessible).body(CREATE), 404);
            assertHidden(other, inaccessible + "/" + id);
        }
        assertHidden(owner, campaignCharacters(owner) + "/" + id);
        assertHidden(other, otherBase + "/" + id);
        assertHidden(owner, base + "/" + UUID.randomUUID());
        assertThat(get(owner, base).required("total").asInt()).isOne();
        assertThat(get(owner, path).required("version").asInt()).isOne();

        // V1 has independent foreign keys. Neither owner may access a mismatched row.
        dsl.update(CHARACTERS).set(CHARACTERS.OWNER_ID, other.userId())
            .where(CHARACTERS.ID.eq(UUID.fromString(id))).execute();
        assertThat(get(owner, base).required("total").asInt()).isZero();
        assertHidden(owner, path);
        assertHidden(other, path);
    }

    private void assertHidden(Session session, String path) {
        for (var request : List.of(json(session, GET, path), json(session, PUT, path).body(UPDATE),
                json(session, PUT, path).body(UPDATE.replace("\"version\":1", "\"version\":9")),
                json(session, DELETE, path))) {
            var hidden = problem(request, 404);
            assertThat(hidden.required("detail").asString()).isEqualTo("Character not found");
            assertThat(hidden.has("currentVersion")).isFalse();
        }
    }

    @Test
    void paginatesWithinOneCampaignByLatestUpdateThenId() {
        var owner = devLogin("character_pages");
        String base = campaignCharacters(owner);
        String first = create(owner, base).required("id").asString();
        String second = create(owner, base).required("id").asString();
        String third = create(owner, base).required("id").asString();
        create(owner, campaignCharacters(owner));
        dsl.update(CHARACTERS).set(CHARACTERS.UPDATED_AT, OffsetDateTime.parse("2020-01-01T00:00:00Z"))
            .where(CHARACTERS.ID.in(UUID.fromString(second), UUID.fromString(third))).execute();
        json(owner, PUT, base + "/" + first).body(UPDATE).retrieve().toBodilessEntity();
        var tied = List.of(second, third).stream().sorted().toList();
        var page = get(owner, base);
        assertThat(page.required("page").asInt()).isZero();
        assertThat(page.required("size").asInt()).isEqualTo(20);
        assertThat(page.required("total").asInt()).isEqualTo(3);
        assertThat(page.at("/items/0/id").asString()).isEqualTo(first);
        assertThat(page.at("/items/1/id").asString()).isEqualTo(tied.getFirst());
        assertThat(page.at("/items/2/id").asString()).isEqualTo(tied.getLast());

        var last = get(owner, base + "?page=1&size=2");
        assertThat(last.required("page").asInt()).isOne();
        assertThat(last.required("size").asInt()).isEqualTo(2);
        assertThat(last.required("total").asInt()).isEqualTo(3);
        assertThat(last.required("items").size()).isOne();
        assertThat(last.at("/items/0")).isEqualTo(page.at("/items/2"));
        var beyond = get(owner, base + "?page=2147483647&size=100");
        assertThat(beyond.required("total").asInt()).isEqualTo(3);
        assertThat(beyond.required("items").isEmpty()).isTrue();
        for (String query : List.of("page=-1", "size=0", "size=101", "size=abc")) {
            problem(json(owner, GET, base + "?" + query), 400);
        }
    }

    @Test
    void validatesClosedSchemasAndLimitsBeforeWriting() {
        var owner = devLogin("character_validation");
        String base = campaignCharacters(owner);
        String text = "x".repeat(1001);
        var invalid = Map.of("name", "  ", "archetype", "x".repeat(201),
            "coreIdentity", Map.of("schemaVersion", 2, "goal", text, "wound", text,
                "principles", Collections.nCopies(21, "rule"), "fears", List.of("x".repeat(501))),
            "voiceProfile", Map.of("schemaVersion", 0, "pace", text, "favoritePhrases", List.of(text)),
            "sessionState", Map.of("emotionalTone", text, "activeHooks", Collections.nCopies(21, "hook")));
        var errors = problem(json(owner, POST, base).body(invalid), 400).required("errors");
        assertThat(errors.propertyNames()).contains("name", "archetype", "coreIdentity.schemaVersion",
            "coreIdentity.goal", "coreIdentity.wound", "coreIdentity.principles", "coreIdentity.fears[0]",
            "coreIdentity.antiPatterns", "voiceProfile.schemaVersion", "voiceProfile.pace",
            "voiceProfile.favoritePhrases[0]", "voiceProfile.verbalTics", "voiceProfile.physicalHabits",
            "sessionState.schemaVersion", "sessionState.emotionalTone", "sessionState.activeHooks");

        for (String request : List.of("{", "{}", CREATE.replace("Iris", " "), CREATE.replace("Iris", "x".repeat(201)),
                CREATE.replace("\"name\"", "\"ownerId\":1,\"name\""),
                CREATE.replace("\"name\"", "\"archetype\":null,\"name\""),
                CREATE.replace("\"goal\"", "\"extra\":0,\"goal\""),
                CREATE.replace("\"pace\"", "\"extra\":0,\"pace\""),
                CREATE.replace("\"emotionalTone\"", "\"extra\":0,\"emotionalTone\""),
                CREATE.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
                CREATE.replace("\"schemaVersion\":1", "\"schemaVersion\":1.5"),
                CREATE.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                CREATE.replace("\"Slow\"", "false"), CREATE.replace("\"Key\"", "null"))) {
            problem(json(owner, POST, base).body(request), 400);
        }
        assertThat(get(owner, base).required("total").asInt()).isZero();
        String path = base + "/" + create(owner, base).required("id").asString();
        var missing = problem(json(owner, PUT, path).body("{}"), 400).required("errors");
        assertThat(missing.propertyNames()).contains("name", "archetype", "version",
            "coreIdentity", "voiceProfile", "sessionState");
        for (String request : List.of(UPDATE.replace("\"version\":1", "\"version\":0"),
                UPDATE.replace("\"version\":1", "\"version\":1,\"extra\":1"),
                UPDATE.replace("activeHooks", "active_hooks"), UPDATE.replace("Fern", " "))) {
            problem(json(owner, PUT, path).body(request), 400);
        }
        assertThat(get(owner, path).required("version").asInt()).isOne();
    }

    @Test
    void acceptsInclusiveLimitsAndDropsOnlyEmptyEntriesAcrossAllBlocks() {
        var owner = devLogin("character_limits");
        String base = campaignCharacters(owner);
        String name = "n".repeat(200);
        String goal = "g".repeat(1000);
        var phrases = Collections.nCopies(20, "p".repeat(500));
        var request = CREATE.replace("Iris", name).replace("Return", goal)
            .replace("[\"  Wait!  \"]", mapper.writeValueAsString(phrases))
            .replace("[\"Nods\"]", "[\"\"]").replace("[\"Key\",\"Map\"]", "[\"\",\"Map\",\"\"]");
        var created = json(owner, POST, base).body(request).retrieve().body(JsonNode.class);
        assertThat(created.required("name").asString()).isEqualTo(name);
        assertThat(created.at("/coreIdentity/goal").asString()).isEqualTo(goal);
        assertThat(created.at("/coreIdentity/principles")).isEqualTo(mapper.readTree("[\"Trust\",\"Trust\"]"));
        assertThat(created.at("/voiceProfile/favoritePhrases")).isEqualTo(mapper.valueToTree(phrases));
        assertThat(created.at("/voiceProfile/physicalHabits")).isEqualTo(mapper.readTree("[]"));
        assertThat(created.at("/sessionState/activeHooks")).isEqualTo(mapper.readTree("[\"Map\"]"));
    }

    @Test
    void publishesClosedBlocksWithNumericVersionsAndSharedListLimits() {
        var schemas = http.get().uri("/api/v1/openapi.json").retrieve().body(JsonNode.class)
            .at("/components/schemas");
        for (String block : List.of("CoreIdentity", "VoiceProfile", "SessionState")) {
            var schema = schemas.required(block);
            assertThat(schema.required("additionalProperties").asBoolean()).isFalse();
            assertThat(schema.at("/properties/schemaVersion/enum")).isEqualTo(mapper.readTree("[1]"));
            assertThat(schema.required("required").size()).isEqualTo(schema.required("properties").size());
        }
        assertThat(schemas.at("/StringList/maxItems").asInt()).isEqualTo(20);
        assertThat(schemas.at("/StringList/items/maxLength").asInt()).isEqualTo(500);
        assertThat(schemas.at("/CharacterCreateRequest/properties/archetype/default").asString()).isEmpty();
    }

    @Test
    void requiresSessionAndCsrf() {
        var owner = devLogin("character_security");
        String base = campaignCharacters(owner);
        problem(http.get().uri(base), 401);
        String path = base + "/" + create(owner, base).required("id").asString();
        for (var request : List.of(http.post().uri(base).body(CREATE), http.put().uri(path).body(UPDATE),
                http.delete().uri(path))) {
            int status = request.cookie("DNDPREP_SESSION", owner.sessionCookie())
                .cookie("XSRF-TOKEN", owner.csrfToken())
                .exchange((sent, response) -> response.getStatusCode().value());
            assertThat(status).isEqualTo(403);
        }
        assertThat(get(owner, path).required("version").asInt()).isOne();
    }

    private String campaignCharacters(Session owner) {
        var campaign = json(owner, POST, CAMPAIGNS).body(Map.of("title", "North")).retrieve().body(JsonNode.class);
        return CAMPAIGNS + "/" + campaign.required("id").asString() + "/characters";
    }

    private JsonNode create(Session owner, String base) {
        var result = json(owner, POST, base).body(CREATE).retrieve().toEntity(JsonNode.class);
        assertThat(result.getStatusCode().value()).isEqualTo(201);
        return result.getBody();
    }

    private JsonNode get(Session session, String path) {
        return json(session, GET, path).retrieve().body(JsonNode.class);
    }

    private JsonNode problem(RestClient.RequestHeadersSpec<?> request, int status) {
        return request.exchange((sent, response) -> {
            assertThat(response.getStatusCode().value()).as("%s %s", sent.getMethod(), sent.getURI()).isEqualTo(status);
            assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
            var body = mapper.readTree(response.getBody());
            assertThat(body.required("status").asInt()).isEqualTo(status);
            if (status == 400) {
                assertThat(body.required("errors").isEmpty()).isFalse();
            }
            return body;
        });
    }
}
