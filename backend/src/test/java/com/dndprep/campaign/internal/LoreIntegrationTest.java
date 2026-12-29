package com.dndprep.campaign.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.table;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.campaign.LoreEntryType;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LoreIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final String BASE = "/api/v1/campaigns/";
    private static final String CREATE = """
        {"entryType":"NPC","title":"  Страж  "}
        """;
    private static final String UPDATE = """
        {"entryType":"SECRET","title":" Страж ","content":"","tags":[" Sea ", " ", "ЛЁД","SEA"],"pinned":true,"version":1}
        """;

    @Autowired private DSLContext dsl;
    @Autowired private JsonMapper mapper;
    @Autowired private LoreRepository repository;
    @Autowired private TransactionTemplate transactions;

    private Session owner;
    private UUID campaignId;
    private String path;

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.gemini.base-url", GEMINI::baseUrl);
        registry.add("app.gemini.api-key", () -> "");
    }

    @AfterAll
    static void stopStub() {
        GEMINI.close();
    }

    @AfterEach
    void noGeminiCalls() {
        assertThat(GEMINI.requestCount()).isZero();
    }

    @BeforeEach
    void setUpCampaign() {
        owner = devLogin("lore_owner");
        campaignId = campaign(owner);
        path = BASE + campaignId + "/lore";
    }

    @Test
    void createsReadsAndDeletesWithDefaultsAndPrivateStorage() {
        JsonNode created = response(json(owner, POST, path).body(CREATE), 201);
        UUID id = id(created);
        assertThat(created.size()).isEqualTo(10);
        assertThat(created.required("campaignId").asString()).isEqualTo(campaignId.toString());
        assertThat(created.required("entryType").asString()).isEqualTo("NPC");
        assertThat(created.required("title").asString()).isEqualTo("Страж");
        assertThat(created.required("content").asString()).isEmpty();
        assertThat(created.required("tags").isEmpty()).isTrue();
        assertThat(created.required("pinned").booleanValue()).isFalse();
        assertThat(created.required("version").intValue()).isOne();
        assertThat(created.required("updatedAt")).isEqualTo(created.required("createdAt"));
        assertThat(get("/" + id)).isEqualTo(created);
        assertUnembedded(id);
        assertEvent(id, 1, "9c99676ae6304e6954cc1d11839eeea68dd01d5f33257c25bb35dc892e6180db");

        var deleted = json(owner, DELETE, path + "/" + id).retrieve().toBodilessEntity();
        assertThat(deleted.getStatusCode().value()).isEqualTo(204);
        response(json(owner, GET, path + "/" + id), 404);
        response(json(owner, DELETE, path + "/" + id), 404);
        assertThat(get("").required("total").intValue()).isZero();
        assertThat(events(id)).hasSize(1);
    }

    @Test
    void preservesVectorForNonTextEditsAndResetsItForContentOrTitleChangesOnly() {
        UUID id = create(CREATE);
        String url = path + "/" + id;
        var time = OffsetDateTime.parse("2025-01-01T00:00:00Z");
        var vector = new float[768];
        vector[0] = 1;
        embed(id, time, vector);
        var saved = response(json(owner, PUT, url).body(UPDATE), 200);
        assertThat(saved.required("version").intValue()).isEqualTo(2);
        assertThat(saved.required("entryType").asString()).isEqualTo("SECRET");
        assertThat(saved.required("tags")).isEqualTo(mapper.readTree("""
            ["sea","лёд"]
            """));
        assertThat(saved.required("pinned").booleanValue()).isTrue();
        assertThat(saved).isEqualTo(get("/" + id));
        assertThat(events(id)).hasSize(1);
        var stored = dsl.select(L.EMBEDDING, L.EMBEDDING_MODEL, L.EMBEDDING_UPDATED_AT)
            .from(L).where(L.ID.eq(id)).fetchSingle();
        assertThat(stored.value1()).containsExactly(vector);
        assertThat(stored.value2()).isEqualTo("test-model");
        assertThat(stored.value3()).isEqualTo(time);

        String content = """
            {"entryType":"SECRET","title":"Страж","content":"  Огни\\n","tags":[],"pinned":false,"version":2}
            """;
        var edited = response(json(owner, PUT, url).body(content), 200);
        assertThat(edited.required("version").intValue()).isEqualTo(3);
        assertUnembedded(id);
        assertEvent(id, 3, "2ccf75fe376d3a29e48ab584fd802c7b9ccc255f3ce7ec0cdb50aaaac5e4e356");
        embed(id, time, vector);
        String rename = content.replace("Страж", "  Сова ").replace(":2", ":3");
        var renamed = response(json(owner, PUT, url).body(rename), 200);
        assertThat(renamed.required("version").intValue()).isEqualTo(4);
        assertUnembedded(id);
        assertEvent(id, 4, "ab2e6a648a7cec181087a3df8c583bc749056b0b7b655345d3266c0ca567b27f");

        var stale = response(json(owner, PUT, url).body(content), 412);
        assertThat(stale.required("currentVersion").intValue()).isEqualTo(4);
        assertThat(get("/" + id)).isEqualTo(renamed);
        assertThat(events(id)).hasSize(3);
    }

    @Test
    void competingTextChangesCommitOneEditAndOneAdditionalEvent() throws Exception {
        UUID id = create(CREATE);
        var requests = List.of("West", "East").stream().map(title ->
            CompletableFuture.supplyAsync(() -> json(owner, PUT, path + "/" + id)
                .body(UPDATE.replace("Страж", title))
                .exchange((request, response) -> response.getStatusCode().value()))
        ).toList();
        assertThat(List.of(requests.getFirst().get(10, TimeUnit.SECONDS), requests.getLast().get(10, TimeUnit.SECONDS)))
            .containsExactlyInAnyOrder(200, 412);
        var saved = get("/" + id);
        assertThat(saved.required("version").intValue()).isEqualTo(2);
        assertThat(saved.required("title").asString()).isIn("West", "East");
        assertThat(events(id)).extracting(event -> event.required("entryVersion").intValue())
            .containsExactlyInAnyOrder(1, 2);
    }

    @Test
    void rollsBackTheTextAndItsPublicationTogether() {
        UUID id = create(CREATE);
        transactions.executeWithoutResult(tx -> {
            repository.update(owner.userId(), campaignId, id,
                new LoreEntryUpdateRequest(LoreEntryType.NPC, "Change", "", List.of(), false, 1));
            assertThat(events(id)).hasSize(2);
            tx.setRollbackOnly();
        });
        assertThat(get("/" + id).required("version").intValue()).isOne();
        assertThat(events(id)).hasSize(1);
    }

    @Test
    void filtersBeforeCountingAndSortsByPinnedRecencyAndId() {
        UUID pinned = create(Map.of("title", "Gate", "entryType", "LOCATION", "tags", List.of(" City "), "pinned", true));
        UUID recent = create(Map.of("title", "Guard", "entryType", "NPC", "tags", List.of("City", "Guild")));
        UUID first = create(Map.of("title", "Festival", "entryType", "EVENT", "tags", List.of("City Hall")));
        UUID second = create(Map.of("title", "Guild", "entryType", "FACTION", "tags", List.of("guild")));
        dsl.update(L).set(L.UPDATED_AT, OffsetDateTime.parse("2020-01-01T00:00:00Z"))
            .where(L.ID.in(pinned, first, second)).execute();
        var tied = List.of(first.toString(), second.toString()).stream().sorted().toList();
        var page = get("");
        assertThat(page.required("total").intValue()).isEqualTo(4);
        assertThat(page.required("page").intValue()).isZero();
        assertThat(page.required("size").intValue()).isEqualTo(20);
        assertThat(ids(page)).containsExactly(pinned.toString(), recent.toString(), tied.getFirst(), tied.getLast());
        var next = get("?size=2&page=1");
        assertThat(ids(next)).isEqualTo(tied);
        assertThat(next.required("total").intValue()).isEqualTo(4);
        assertThat(next.required("page").intValue()).isOne();
        assertThat(next.required("size").intValue()).isEqualTo(2);
        var beyond = get("?page=2147483647&size=100");
        assertThat(ids(beyond)).isEmpty();
        assertThat(beyond.required("total").intValue()).isEqualTo(4);
        assertThat(ids(get("?entryType=NPC"))).containsExactly(recent.toString());
        assertThat(ids(get("?pinned=true"))).containsExactly(pinned.toString());
        var filtered = get("?tag=  CiTY ");
        assertThat(ids(filtered)).containsExactly(pinned.toString(), recent.toString());
        assertThat(filtered.required("total").intValue()).isEqualTo(2);
        assertThat(ids(get("?tag=city&entryType=NPC&pinned=false"))).containsExactly(recent.toString());
        assertThat(ids(get("?tag=city&entryType=NPC&pinned=true"))).isEmpty();
    }

    @Test
    void requiresAuthenticationAndCsrf() {
        http.get().uri(path).exchange((request, response) -> {
            assertThat(response.getStatusCode().value()).isEqualTo(401);
            return null;
        });
        http.post().uri(path).cookie("DNDPREP_SESSION", owner.sessionCookie())
            .contentType(MediaType.APPLICATION_JSON).body(CREATE)
            .exchange((request, response) -> {
                assertThat(response.getStatusCode().value()).isEqualTo(403);
                return null;
            });
        assertThat(get("").required("total").intValue()).isZero();
    }

    @Test
    void hidesForeignMissingAndWrongCampaignEntriesEvenWithStaleVersions() {
        UUID id = create(CREATE);
        var other = devLogin("lore_other");
        for (String url : List.of(path, BASE + UUID.randomUUID() + "/lore")) {
            notFound(json(other, GET, url));
            notFound(json(other, POST, url).body(CREATE));
            inaccessible(other, url + "/" + id);
        }
        inaccessible(other, BASE + campaign(other) + "/lore/" + id);
        inaccessible(owner, BASE + campaign(owner) + "/lore/" + id);
        inaccessible(owner, path + "/" + UUID.randomUUID());
        assertThat(get("").required("total").intValue()).isOne();
        assertThat(get("/" + id).required("version").intValue()).isOne();
        assertThat(events(id)).hasSize(1);
    }

    @Test
    void rejectsMalformedBodiesUnknownFieldsAndInvalidTypesAndLimits() {
        for (String query : List.of("page=-1", "size=0", "size=101", "size=x", "tag=  ",
                "tag=" + "a".repeat(51), "entryType=ITEM", "entryType=", "pinned=1", "pinned=maybe")) {
            var problem = response(json(owner, GET, path + "?" + query), 400);
            assertThat(problem.required("errors").has(query.split("=")[0])).as(query).isTrue();
        }
        for (String invalid : List.of("{", "{}", CREATE.replace("NPC", "ITEM"),
                CREATE.replace("\"NPC\"", "0"), CREATE.replace("Страж", ""),
                CREATE.replace("Страж", "x".repeat(201)), CREATE.replace("\"  Страж  \"", "true"))) {
            invalid(json(owner, POST, path).body(invalid));
        }
        for (String field : List.of("\"tags\":[null]", "\"tags\":null", "\"tags\":[1]", "\"tags\":\"x\"",
                "\"pinned\":\"false\"", "\"pinned\":null", "\"metadata\":{}", "\"content\":null",
                "\"content\":42", "\"content\":\"" + "x".repeat(20001) + "\"",
                "\"tags\":[\"" + "x".repeat(51) + "\"]")) {
            invalid(json(owner, POST, path).body(CREATE.replace("}", "," + field + "}")));
        }
        var tags = new ArrayList<>(IntStream.range(0, 21).mapToObj(i -> "tag" + i).toList());
        invalid(json(owner, POST, path).body(Map.of("entryType", "NPC", "title", "A", "tags", tags)));
        assertThat(get("").required("total").intValue()).isZero();

        tags.removeLast();
        tags.set(0, " " + "X".repeat(50) + " ");
        tags.addAll(List.of(" TAG1 ", "", "  "));
        var created = response(json(owner, POST, path).body(Map.of(
            "entryType", "NPC", "title", " " + "x".repeat(200) + " ", "tags", tags,
            "content", "abc ".repeat(5000))), 201);
        assertThat(created.required("tags").size()).isEqualTo(20);
        assertThat(created.at("/tags/0").asString()).isEqualTo("x".repeat(50));
        String url = path + "/" + id(created);
        var missing = response(json(owner, PUT, url).body(CREATE), 400);
        assertThat(missing.required("errors").propertyNames()).contains("content", "tags", "pinned", "version");
        for (String invalid : List.of(UPDATE.replace(":1", ":0"), UPDATE.replace(":1", ":1.5"),
                UPDATE.replace(":1", ":\"1\""), UPDATE.replace("\"SEA\"", "null"),
                UPDATE.replace("Sea", "x".repeat(51)), UPDATE.replace("}", ",\"ownerId\":1}"))) {
            invalid(json(owner, PUT, url).body(invalid));
        }
        assertThat(get("/" + id(created))).isEqualTo(created);
    }

    private void inaccessible(Session user, String url) {
        notFound(json(user, GET, url));
        notFound(json(user, PUT, url).body(UPDATE));
        notFound(json(user, PUT, url).body(UPDATE.replace(":1", ":9")));
        notFound(json(user, DELETE, url));
    }

    private void notFound(RestClient.RequestBodySpec request) {
        var problem = response(request, 404);
        assertThat(problem.required("detail").asString()).isEqualTo("Lore resource not found");
        assertThat(problem.has("currentVersion")).isFalse();
    }

    private void invalid(RestClient.RequestBodySpec request) {
        assertThat(response(request, 400).required("errors").isEmpty()).isFalse();
    }

    private UUID campaign(Session user) {
        return id(response(json(user, POST, "/api/v1/campaigns").body(Map.of("title", "City")), 201));
    }

    private UUID create(Object body) {
        return id(response(json(owner, POST, path).body(body), 201));
    }

    private JsonNode get(String suffix) {
        return response(json(owner, GET, path + suffix), 200);
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.required("id").asString());
    }

    private static List<String> ids(JsonNode page) {
        return page.required("items").valueStream().map(item -> item.required("id").asString()).toList();
    }

    private static JsonNode response(RestClient.RequestBodySpec request, int status) {
        var response = request.retrieve().onStatus(code -> code.isError(), (req, res) -> {}).toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        if (status >= 400) {
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(response.getBody().required("status").intValue()).isEqualTo(status);
        }
        return response.getBody();
    }

    private void embed(UUID id, OffsetDateTime time, float[] vector) {
        dsl.update(L).set(L.EMBEDDING, vector).set(L.EMBEDDING_MODEL, "test-model")
            .set(L.EMBEDDING_UPDATED_AT, time).where(L.ID.eq(id)).execute();
    }

    private void assertUnembedded(UUID id) {
        var row = dsl.select(L.EMBEDDING, L.EMBEDDING_MODEL, L.EMBEDDING_UPDATED_AT, L.METADATA)
            .from(L).where(L.ID.eq(id)).fetchSingle();
        assertThat(row.value1()).isNull();
        assertThat(row.value2()).isNull();
        assertThat(row.value3()).isNull();
        assertThat(row.value4()).isEqualTo(JSONB.valueOf("{\"schema_version\":1}"));
    }

    private List<JsonNode> events(UUID id) {
        var payload = field(name("serialized_event"), String.class);
        return dsl.select(payload).from(table(name("public", "event_publication")))
            .where(field(name("event_type"), String.class).eq("com.dndprep.campaign.LoreEntryContentChanged"))
            .and(payload.contains(id.toString()))
            .fetch(row -> mapper.readTree(row.value1()));
    }

    private void assertEvent(UUID id, int version, String hash) {
        assertThat(events(id)).filteredOn(event -> event.required("entryVersion").intValue() == version)
            .singleElement().satisfies(event -> {
                assertThat(event.size()).isEqualTo(7);
                assertThat(event.required("eventVersion").intValue()).isOne();
                assertThat(event.required("loreEntryId").asString()).isEqualTo(id.toString());
                assertThat(event.required("campaignId").asString()).isEqualTo(campaignId.toString());
                assertThat(event.required("ownerId").asString()).isEqualTo(owner.userId().toString());
                assertThat(event.required("contentHash").asString()).isEqualTo(hash);
                assertThat(Instant.parse(event.required("occurredAt").asString())).isBeforeOrEqualTo(Instant.now());
            });
    }
}
