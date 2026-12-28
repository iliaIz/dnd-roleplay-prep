package com.dndprep.campaign;

import static com.dndprep.shared.jooq.generated.campaign.tables.Campaigns.CAMPAIGNS;
import static com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries.LORE_ENTRIES;
import static com.dndprep.shared.jooq.generated.character.tables.Characters.CHARACTERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dndprep.AbstractIntegrationTest;
import jakarta.servlet.http.Cookie;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class CampaignIntegrationTest extends AbstractIntegrationTest {

    private static final String BASE = "/api/v1/campaigns";
    private static final String LAWS = """
        {"schemaVersion":1,"laws":["Magic costs time"],"taboos":["Iron"],"atmosphere":"Cold fog"}
        """;
    private static final String UPDATE = """
        {"title":"  Changed  ","tone":"Quiet","worldLaws":%s,"version":1}
        """.formatted(LAWS);

    @Autowired MockMvc mvc;
    @Autowired DSLContext dsl;
    @Autowired JsonMapper json;

    @Test
    void publishesNumericSchemaVersionAndCreationDefaultsForGeneratedClients() throws Exception {
        var schemas = body(mvc.perform(get("/api/v1/openapi.json")).andExpect(status().isOk()))
            .at("/components/schemas");
        assertThat(schemas.at("/WorldLaws/properties/schemaVersion/enum")).isEqualTo(json.readTree("[1]"));
        var create = schemas.at("/CampaignCreateRequest/properties");
        assertThat(create.at("/tone/default").asString()).isEmpty();
        assertThat(create.at("/worldLaws/default")).isEqualTo(json.readTree("""
            {"schemaVersion":1,"laws":[],"taboos":[],"atmosphere":""}
            """));
        assertThat(schemas.at("/ProblemDetail/properties/currentVersion/type").asString()).isEqualTo("integer");
    }

    @Test
    void onlyOneConcurrentPutCanClaimTheSameVersion(@LocalServerPort int port) throws Exception {
        var owner = login("campaign_concurrent");
        var client = RestClient.builder()
            .baseUrl("http://localhost:" + port + BASE)
            .defaultHeader(HttpHeaders.COOKIE, "DNDPREP_SESSION=" + owner.session().getValue()
                + "; XSRF-TOKEN=" + owner.csrf().getValue())
            .defaultHeader("X-XSRF-TOKEN", owner.csrf().getValue())
            .build();
        var created = client.post().contentType(MediaType.APPLICATION_JSON)
            .body("""
                {"title":"Original","tone":"Quiet","worldLaws":%s}
                """.formatted(LAWS))
            .retrieve().toEntity(JsonNode.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        assertThat(created.getBody().get("worldLaws")).isEqualTo(json.readTree(LAWS));
        String path = "/" + created.getBody().get("id").asString();
        var requests = List.of("West", "East").stream().map(title ->
            CompletableFuture.supplyAsync(() -> client.put().uri(path)
                .contentType(MediaType.APPLICATION_JSON).body(UPDATE.replace("Changed", title))
                .exchange((request, response) -> response.getStatusCode().value()))
        ).toList();
        assertThat(List.of(requests.getFirst().get(10, TimeUnit.SECONDS), requests.getLast().get(10, TimeUnit.SECONDS)))
            .containsExactlyInAnyOrder(200, 412);
        var saved = client.get().uri(path).retrieve().body(JsonNode.class);
        assertThat(saved.get("version").asInt()).isEqualTo(2);
        assertThat(saved.get("title").asString()).isIn("West", "East");
    }

    @Test
    void createsDefaultsAndRoundTripsWorldLawsThroughVersionedUpdates() throws Exception {
        var owner = login("campaign_owner");
        var secondSession = login("campaign_owner");
        var created = perform(owner, post(BASE).content("""
            {"title":"  North  "}
            """)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.title").value("North"))
            .andExpect(jsonPath("$.tone").value(""))
            .andExpect(jsonPath("$.worldLaws.schemaVersion").value(1))
            .andExpect(jsonPath("$.worldLaws.laws").isEmpty())
            .andExpect(jsonPath("$.worldLaws.taboos").isEmpty())
            .andExpect(jsonPath("$.worldLaws.atmosphere").value(""))
            .andExpect(jsonPath("$.version").value(1))
            .andExpect(jsonPath("$.ownerId").doesNotExist());
        JsonNode original = body(created);
        UUID id = UUID.fromString(original.get("id").asString());
        String path = BASE + "/" + id;
        created.andExpect(header().string("Location", path));
        assertThat(body(perform(secondSession, get(path)).andExpect(status().isOk()))).isEqualTo(original);

        JsonNode updated = body(perform(owner, put(path).content(UPDATE))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.title").value("Changed"))
            .andExpect(jsonPath("$.tone").value("Quiet"))
            .andExpect(jsonPath("$.version").value(2)));
        assertThat(updated.get("worldLaws")).isEqualTo(json.readTree(LAWS));
        assertThat(updated.get("createdAt")).isEqualTo(original.get("createdAt"));
        assertThat(OffsetDateTime.parse(updated.get("updatedAt").asString()))
            .isAfter(OffsetDateTime.parse(original.get("updatedAt").asString()));
        JSONB stored = dsl.select(CAMPAIGNS.WORLD_LAWS).from(CAMPAIGNS)
            .where(CAMPAIGNS.ID.eq(id)).fetchSingle(CAMPAIGNS.WORLD_LAWS);
        assertThat(json.readTree(stored.data())).isEqualTo(json.readTree(LAWS.replace("schemaVersion", "schema_version")));

        perform(secondSession, put(path).content(UPDATE.replace("Changed", "Stale")))
            .andExpect(status().isPreconditionFailed())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(412))
            .andExpect(jsonPath("$.currentVersion").value(2));
        assertThat(body(perform(owner, get(path)).andExpect(status().isOk()))).isEqualTo(updated);
    }

    @Test
    void paginatesByMostRecentlyUpdatedThenIdAndKeepsTotalBeyondLastPage() throws Exception {
        var owner = login("campaign_pages");
        UUID first = create(owner, "first");
        UUID second = create(owner, "second");
        UUID third = create(owner, "third");
        dsl.update(CAMPAIGNS).set(CAMPAIGNS.UPDATED_AT, OffsetDateTime.parse("2020-01-01T00:00:00Z"))
            .where(CAMPAIGNS.ID.in(second, third)).execute();
        perform(owner, put(BASE + "/" + first).content(UPDATE)).andExpect(status().isOk());
        var tied = List.of(second.toString(), third.toString()).stream().sorted().toList();
        perform(owner, get(BASE))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(0))
            .andExpect(jsonPath("$.size").value(20))
            .andExpect(jsonPath("$.total").value(3))
            .andExpect(jsonPath("$.items.length()").value(3))
            .andExpect(jsonPath("$.items[0].id").value(first.toString()))
            .andExpect(jsonPath("$.items[1].id").value(tied.getFirst()))
            .andExpect(jsonPath("$.items[2].id").value(tied.getLast()));
        perform(owner, get(BASE + "?page=1&size=2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.size").value(2))
            .andExpect(jsonPath("$.total").value(3))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value(tied.getLast()));
        perform(owner, get(BASE + "?page=2147483647&size=100"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items").isEmpty())
            .andExpect(jsonPath("$.total").value(3));
        for (String query : List.of("page=-1", "size=0", "size=101", "size=abc")) {
            perform(owner, get(BASE + "?" + query)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors").isNotEmpty());
        }
    }

    @Test
    void foreignAndAbsentCampaignsAreIndistinguishableEvenOnVersionMismatch() throws Exception {
        var owner = login("campaign_private");
        var other = login("campaign_other");
        UUID id = create(owner, "Private");
        perform(other, get(BASE)).andExpect(status().isOk())
            .andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.total").value(0));
        for (UUID target : List.of(id, UUID.randomUUID())) {
            String path = BASE + "/" + target;
            for (var request : List.of(get(path), put(path).content(UPDATE),
                    put(path).content(UPDATE.replace("\"version\":1", "\"version\":9")), delete(path))) {
                perform(other, request).andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("Campaign not found"))
                    .andExpect(jsonPath("$.currentVersion").doesNotExist());
            }
        }
        perform(owner, get(BASE + "/" + id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.title").value("Private"));
    }

    @Test
    void enforcesClosedSchemasAndLimitsBeforeWriting() throws Exception {
        var owner = login("campaign_validation");
        String tooLong = "x".repeat(201);
        var invalid = Map.of("title", "   ", "tone", tooLong, "worldLaws", Map.of(
            "schemaVersion", 2, "laws", Collections.nCopies(21, "rule"),
            "taboos", List.of(tooLong), "atmosphere", "x".repeat(2001)));
        perform(owner, post(BASE).content(json.writeValueAsString(invalid)))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.errors.title").exists())
            .andExpect(jsonPath("$.errors.tone").exists())
            .andExpect(jsonPath("$.errors['worldLaws.schemaVersion']").exists())
            .andExpect(jsonPath("$.errors['worldLaws.laws']").exists())
            .andExpect(jsonPath("$.errors['worldLaws.taboos[0]']").exists())
            .andExpect(jsonPath("$.errors['worldLaws.atmosphere']").exists());

        for (String request : List.of(
            "{", "{}", "{\"title\":true}", "{\"title\":\"" + tooLong + "\"}",
            "{\"title\":\"A\",\"tone\":null}", "{\"title\":\"A\",\"worldLaws\":null}",
            "{\"title\":\"A\",\"ownerId\":123}", "{\"title\":\"A\",\"worldLaws\":{}}",
            "{\"title\":\"A\",\"worldLaws\":" + LAWS.replace("\"Iron\"", "null") + "}",
            "{\"title\":\"A\",\"worldLaws\":" + LAWS.replace(":1,", ":1.5,") + "}",
            "{\"title\":\"A\",\"worldLaws\":" + LAWS.replace("{", "{\"extra\":1,") + "}"
        )) {
            perform(owner, post(BASE).content(request)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors").isNotEmpty());
        }
        perform(owner, get(BASE)).andExpect(jsonPath("$.total").value(0));
        UUID id = create(owner, "Valid");
        String path = BASE + "/" + id;
        perform(owner, put(path).content("{\"title\":\"A\"}")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors.version").exists())
            .andExpect(jsonPath("$.errors.tone").exists())
            .andExpect(jsonPath("$.errors.worldLaws").exists());
        for (String request : List.of(UPDATE.replace("\"version\":1", "\"version\":0"),
                UPDATE.replace("\"version\":1", "\"version\":1,\"extra\":1"),
                UPDATE.replace("schemaVersion", "schema_version"))) {
            perform(owner, put(path).content(request)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors").isNotEmpty());
        }
        perform(owner, get(path)).andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void deleteCascadesToLoreAndCharactersAndReturns404OnRetry() throws Exception {
        var owner = login("campaign_delete");
        UUID id = create(owner, "Vanishing");
        dsl.insertInto(LORE_ENTRIES)
            .set(LORE_ENTRIES.ID, UUID.randomUUID()).set(LORE_ENTRIES.CAMPAIGN_ID, id)
            .set(LORE_ENTRIES.ENTRY_TYPE, "NPC").set(LORE_ENTRIES.TITLE, "Guide")
            .execute();
        dsl.insertInto(CHARACTERS)
            .set(CHARACTERS.ID, UUID.randomUUID()).set(CHARACTERS.CAMPAIGN_ID, id)
            .set(CHARACTERS.OWNER_ID, owner.id()).set(CHARACTERS.NAME, "Traveller")
            .set(CHARACTERS.CORE_IDENTITY, JSONB.valueOf("""
                {"schema_version":1,"goal":"","wound":"","principles":[],"fears":[],"anti_patterns":[]}
                """))
            .set(CHARACTERS.VOICE_PROFILE, JSONB.valueOf("""
                {"schema_version":1,"pace":"","favorite_phrases":[],"verbal_tics":[],"physical_habits":[]}
                """))
            .set(CHARACTERS.SESSION_STATE, JSONB.valueOf("""
                {"schema_version":1,"emotional_tone":"","active_hooks":[]}
                """))
            .execute();
        perform(owner, delete(BASE + "/" + id)).andExpect(status().isNoContent())
            .andExpect(content().string(""));
        assertThat(dsl.fetchExists(LORE_ENTRIES, LORE_ENTRIES.CAMPAIGN_ID.eq(id))).isFalse();
        assertThat(dsl.fetchExists(CHARACTERS, CHARACTERS.CAMPAIGN_ID.eq(id))).isFalse();
        perform(owner, delete(BASE + "/" + id)).andExpect(status().isNotFound());
        perform(owner, get(BASE + "/" + id)).andExpect(status().isNotFound());
    }

    @Test
    void requiresSessionAndCsrfForMutations() throws Exception {
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.status").value(401));
        var owner = login("campaign_security");
        var path = BASE + "/" + create(owner, "Secure");
        for (var request : List.of(post(BASE).content("{\"title\":\"A\"}"), put(path).content(UPDATE), delete(path))) {
            mvc.perform(request.cookie(owner.session(), owner.csrf()).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
        }
        perform(owner, get(BASE)).andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].version").value(1));
    }

    private record User(UUID id, Cookie session, Cookie csrf) {}

    private User login(String username) throws Exception {
        Cookie csrf = mvc.perform(get("/api/v1/auth/providers")).andExpect(status().isOk())
            .andReturn().getResponse().getCookie("XSRF-TOKEN");
        var result = mvc.perform(post("/api/v1/auth/dev-login")
                .cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", username))))
            .andExpect(status().isOk());
        return new User(UUID.fromString(body(result).get("id").asString()),
            result.andReturn().getResponse().getCookie("DNDPREP_SESSION"), csrf);
    }

    private ResultActions perform(User user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.cookie(user.session(), user.csrf())
            .header("X-XSRF-TOKEN", user.csrf().getValue()).contentType(MediaType.APPLICATION_JSON));
    }

    private UUID create(User owner, String title) throws Exception {
        var result = perform(owner, post(BASE).content(json.writeValueAsString(Map.of("title", title))))
            .andExpect(status().isCreated());
        return UUID.fromString(body(result).get("id").asString());
    }

    private JsonNode body(ResultActions result) {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }
}
