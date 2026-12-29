package com.dndprep.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.jooq.impl.DSL.name;
import static org.jooq.impl.DSL.table;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import com.dndprep.AbstractHttpIntegrationTest;
import com.dndprep.GeminiStubServer;
import com.dndprep.shared.jooq.generated.ai.tables.AiUsageLedger;
import com.dndprep.shared.jooq.generated.ai.tables.records.AiUsageLedgerRecord;
import com.dndprep.shared.jooq.generated.campaign.tables.Campaigns;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LoreSearchIntegrationTest extends AbstractHttpIntegrationTest {

    private static final GeminiStubServer GEMINI = new GeminiStubServer();
    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final AiUsageLedger LEDGER = AiUsageLedger.AI_USAGE_LEDGER;
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final String BASE = "/api/v1/campaigns/";
    private static final OffsetDateTime EMBEDDED_AT = OffsetDateTime.parse("2026-01-01T00:00:00Z");

    @Autowired private DSLContext dsl;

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
    void servesFullTextTrigramAndPaginatedBranchesWithoutEmbeddings() {
        Session owner = devLogin("search_text_owner");

        // FTS: Russian morphology and title weight (A) over content weight (B).
        UUID ftsCampaign = campaign(owner);
        UUID titleMatch = insertLore(ftsCampaign, fixed(1, 1), "LOCATION", "Страж ворот", "Древний камень.",
            List.of(), false, null);
        UUID contentMatch = insertLore(ftsCampaign, fixed(1, 2), "NPC", "Таверна", "Страж спит у двери.",
            List.of(), false, null);
        insertLore(ftsCampaign, fixed(1, 3), "EVENT", "Туман", "Совсем про другое.", List.of(), false, null);

        JsonNode ftsPage = search(owner, ftsCampaign, "?q={q}", "страж");
        assertThat(ftsPage.required("total").intValue()).isEqualTo(2);
        assertThat(ftsPage.required("page").intValue()).isZero();
        assertThat(ftsPage.required("size").intValue()).isEqualTo(20);
        List<JsonNode> ftsItems = items(ftsPage);
        assertThat(itemIds(ftsItems)).containsExactly(titleMatch.toString(), contentMatch.toString());
        JsonNode titleItem = ftsItems.getFirst();
        assertThat(matchedBy(titleItem)).containsExactly("FTS", "TRGM");
        assertThat(score(titleItem)).isCloseTo(1.0 / 61 + 1.0 / 61, within(1e-9));
        assertThat(titleItem.required("title").asString()).isEqualTo("Страж ворот");
        assertThat(titleItem.required("entryType").asString()).isEqualTo("LOCATION");
        assertThat(titleItem.required("pinned").booleanValue()).isFalse();
        assertThat(titleItem.required("tags").size()).isZero();
        JsonNode contentItem = ftsItems.get(1);
        assertThat(matchedBy(contentItem)).containsExactly("FTS");
        assertThat(score(contentItem)).isCloseTo(1.0 / 62, within(1e-9));

        // Stemming: "стражи" matches the same lemmas without a literal substring in the titles.
        JsonNode inflected = search(owner, ftsCampaign, "?q={q}", "стражи");
        List<JsonNode> inflectedItems = items(inflected);
        assertThat(itemIds(inflectedItems)).containsExactly(titleMatch.toString(), contentMatch.toString());
        assertThat(matchedBy(inflectedItems.getFirst())).containsExactly("FTS", "TRGM");
        assertThat(score(inflectedItems.getFirst())).isCloseTo(2.0 / 61, within(1e-9));
        assertThat(matchedBy(inflectedItems.get(1))).containsExactly("FTS");
        assertThat(score(inflectedItems.get(1))).isCloseTo(1.0 / 62, within(1e-9));

        // TRGM: substring (ILIKE) and typo (similarity operator), both exclusive to this branch.
        UUID trgmCampaign = campaign(owner);
        UUID library = insertLore(trgmCampaign, fixed(2, 1), "LOCATION", "Библиотека", "Старые книги.",
            List.of(), false, null);
        UUID harbor = insertLore(trgmCampaign, fixed(2, 2), "LOCATION", "Северные ворота", "Каменная арка.",
            List.of(), false, null);
        insertLore(trgmCampaign, fixed(2, 3), "NPC", "Таверна", "Подают эль.", List.of(), false, null);

        JsonNode substring = search(owner, trgmCampaign, "?q={q}", "орот");
        assertThat(substring.required("total").intValue()).isOne();
        List<JsonNode> substringItems = items(substring);
        assertThat(itemIds(substringItems)).containsExactly(harbor.toString());
        assertThat(matchedBy(substringItems.getFirst())).containsExactly("TRGM");
        assertThat(score(substringItems.getFirst())).isCloseTo(1.0 / 61, within(1e-9));

        JsonNode upper = search(owner, trgmCampaign, "?q={q}", "ОРОТ");
        assertThat(itemIds(items(upper))).containsExactly(harbor.toString());
        assertThat(matchedBy(items(upper).getFirst())).containsExactly("TRGM");

        JsonNode typo = search(owner, trgmCampaign, "?q={q}", "Библеотека");
        assertThat(typo.required("total").intValue()).isOne();
        List<JsonNode> typoItems = items(typo);
        assertThat(itemIds(typoItems)).containsExactly(library.toString());
        assertThat(matchedBy(typoItems.getFirst())).containsExactly("TRGM");
        assertThat(score(typoItems.getFirst())).isCloseTo(1.0 / 61, within(1e-9));

        // Without embeddings in the campaign the VECTOR branch is skipped: no HTTP call, no ledger row.
        UUID plainCampaign = campaign(owner);
        UUID x = insertLore(plainCampaign, fixed(4, 1), "LOCATION", "Ворота", "Страж у ворот.",
            List.of(), false, null);
        UUID y = insertLore(plainCampaign, fixed(4, 2), "LOCATION", "Лес", "Страж в лесу.",
            List.of(), false, null);
        JsonNode plainPage = search(owner, plainCampaign, "?q={q}", "страж");
        List<JsonNode> plainItems = items(plainPage);
        assertThat(plainPage.required("total").intValue()).isEqualTo(2);
        assertThat(itemIds(plainItems)).containsExactly(x.toString(), y.toString());
        assertThat(plainItems).allSatisfy(item -> assertThat(matchedBy(item)).containsExactly("FTS"));

        // Pagination and per-branch limit max(50, page*size + size).
        UUID pageCampaign = campaign(owner);
        int total = 70;
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            UUID id = fixed(9, i + 1);
            ids.add(id);
            insertLore(pageCampaign, id, "EVENT", String.format("Запись A%02d", i),
                String.format("Страж A%02d", i), List.of(), false, null);
        }

        // Default page 0 / size 20: per-branch limit is max(50, 0*20 + 20) = 50.
        JsonNode first = search(owner, pageCampaign, "?q={q}", "страж");
        assertThat(first.required("total").intValue()).isEqualTo(50);
        assertThat(first.required("page").intValue()).isZero();
        assertThat(first.required("size").intValue()).isEqualTo(20);
        List<JsonNode> firstItems = items(first);
        assertThat(itemIds(firstItems))
            .containsExactlyElementsOf(ids.subList(0, 20).stream().map(UUID::toString).toList());
        assertThat(score(firstItems.getFirst())).isCloseTo(1.0 / 61, within(1e-9));
        assertThat(score(firstItems.getLast())).isCloseTo(1.0 / 80, within(1e-9));
        assertThat(firstItems).allSatisfy(item -> assertThat(matchedBy(item)).containsExactly("FTS"));

        // Page 2 / size 20: limit max(50, 60) = 60, so total grows to 60 and items are ranks 41..60.
        JsonNode deep = search(owner, pageCampaign, "?q={q}&page=2&size=20", "страж");
        assertThat(deep.required("total").intValue()).isEqualTo(60);
        assertThat(deep.required("page").intValue()).isEqualTo(2);
        assertThat(itemIds(items(deep)))
            .containsExactlyElementsOf(ids.subList(40, 60).stream().map(UUID::toString).toList());

        // Page 3 / size 20: limit max(50, 80) = 80 covers all 70 entries; last partial page has 10 items.
        JsonNode last = search(owner, pageCampaign, "?q={q}&page=3&size=20", "страж");
        assertThat(last.required("total").intValue()).isEqualTo(70);
        assertThat(itemIds(items(last)))
            .containsExactlyElementsOf(ids.subList(60, 70).stream().map(UUID::toString).toList());

        // Beyond the range: empty items, total still reported.
        JsonNode beyond = search(owner, pageCampaign, "?q={q}&page=4&size=20", "страж");
        assertThat(beyond.required("total").intValue()).isEqualTo(70);
        assertThat(beyond.required("page").intValue()).isEqualTo(4);
        assertThat(items(beyond)).isEmpty();

        // Huge page numbers stay bounded by the per-branch candidate cap and still return an empty page.
        JsonNode huge = search(owner, pageCampaign, "?q={q}&page=2147483647&size=100", "страж");
        assertThat(huge.required("total").intValue()).isEqualTo(70);
        assertThat(huge.required("page").intValue()).isEqualTo(Integer.MAX_VALUE);
        assertThat(items(huge)).isEmpty();

        assertThat(GEMINI.requestCount()).isZero();
        assertThat(ledger(owner)).isEmpty();
    }

    @Test
    void fusesBranchesWithRrfOrderMatchedByUnionAndSuccessLedger() {
        Session owner = devLogin("search_rrf_owner");
        UUID campaignId = campaign(owner);
        UUID e1 = insertLore(campaignId, fixed(3, 1), "LOCATION", "Таверна «Пьяный гном»", "Здесь подают эль.",
            List.of("city"), true, unit(0));
        UUID e2 = insertLore(campaignId, fixed(3, 2), "NPC", "Старый трактир", "Таверна закрыта на ремонт.",
            List.of(), false, unit(1));
        UUID e3 = insertLore(campaignId, fixed(3, 3), "LOCATION", "Таверна у моста", "Тихое место.",
            List.of("city"), false, null);

        List<String> before = state(campaignId);
        int publicationsBefore = publicationCount();

        JsonNode page = search(owner, campaignId, "?q={q}", "таверна");
        List<JsonNode> items = items(page);
        assertThat(page.required("total").intValue()).isEqualTo(3);
        // e1: FTS rank 1, TRGM rank 2, VECTOR rank 1; e3: FTS rank 2, TRGM rank 1; e2: FTS rank 3, VECTOR rank 2.
        assertThat(itemIds(items)).containsExactly(e1.toString(), e3.toString(), e2.toString());

        JsonNode item1 = item(items, e1);
        assertThat(matchedBy(item1)).containsExactly("FTS", "TRGM", "VECTOR");
        assertThat(score(item1)).isCloseTo(2.0 / 61 + 1.0 / 62, within(1e-9));
        assertThat(item1.required("title").asString()).isEqualTo("Таверна «Пьяный гном»");
        assertThat(item1.required("entryType").asString()).isEqualTo("LOCATION");
        assertThat(item1.required("tags").valueStream().map(JsonNode::asString).toList()).containsExactly("city");
        assertThat(item1.required("pinned").booleanValue()).isTrue();
        assertThat(item1.required("snippet").asString()).contains("Таверна");

        JsonNode item3 = item(items, e3);
        assertThat(matchedBy(item3)).containsExactly("FTS", "TRGM");
        assertThat(score(item3)).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-9));

        JsonNode item2 = item(items, e2);
        assertThat(matchedBy(item2)).containsExactly("FTS", "VECTOR");
        assertThat(score(item2)).isCloseTo(1.0 / 63 + 1.0 / 62, within(1e-9));

        assertThat(GEMINI.requestCount()).isOne();
        var request = GEMINI.requests().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.model()).isEqualTo("gemini-embedding-001");
        assertThat(request.outputDimensionality()).isEqualTo(768);
        assertThat(request.path()).contains("gemini-embedding-001:");
        assertThat(request.body()).contains("таверна");

        List<AiUsageLedgerRecord> ledger = ledger(owner);
        assertThat(ledger).hasSize(1);
        assertLookup(ledger.getFirst(), owner, "SUCCESS");

        assertThat(state(campaignId)).isEqualTo(before);
        assertThat(publicationCount()).isEqualTo(publicationsBefore);
    }

    @Test
    void fallsBackToTextBranchesOnStubFailureAndRecovers() {
        Session owner = devLogin("search_error_owner");
        UUID campaignId = campaign(owner);
        UUID e1 = insertLore(campaignId, fixed(5, 1), "LOCATION", "Таверна «Пьяный гном»", "Здесь подают эль.",
            List.of(), false, unit(0));
        UUID e2 = insertLore(campaignId, fixed(5, 2), "LOCATION", "Таверна у моста", "Тихое место.",
            List.of(), false, null);

        GEMINI.respondWithError(429);
        JsonNode after429 = search(owner, campaignId, "?q={q}", "таверна");
        List<JsonNode> fallbackItems = items(after429);
        assertThat(after429.required("total").intValue()).isEqualTo(2);
        // Equal RRF sums tie on score, so entryId ascending decides.
        assertThat(itemIds(fallbackItems)).containsExactly(e1.toString(), e2.toString());
        assertThat(matchedBy(fallbackItems.getFirst())).containsExactly("FTS", "TRGM");
        assertThat(matchedBy(fallbackItems.get(1))).containsExactly("FTS", "TRGM");
        assertThat(score(fallbackItems.getFirst())).isCloseTo(1.0 / 61 + 1.0 / 62, within(1e-9));
        assertThat(score(fallbackItems.get(1))).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-9));
        assertThat(GEMINI.requestCount()).isOne();
        assertThat(ledger(owner)).hasSize(1);
        assertLookup(ledger(owner).getFirst(), owner, "ERROR");

        GEMINI.respondWithError(500);
        JsonNode after500 = search(owner, campaignId, "?q={q}", "таверна");
        assertThat(after500.required("total").intValue()).isEqualTo(2);
        assertThat(itemIds(items(after500))).containsExactly(e1.toString(), e2.toString());
        assertThat(GEMINI.requestCount()).isEqualTo(2);
        List<AiUsageLedgerRecord> errors = ledger(owner);
        assertThat(errors).hasSize(2);
        assertThat(errors).allSatisfy(row -> assertLookup(row, owner, "ERROR"));

        GEMINI.respondWithSuccess();
        JsonNode recovered = search(owner, campaignId, "?q={q}", "таверна");
        List<JsonNode> recoveredItems = items(recovered);
        assertThat(recovered.required("total").intValue()).isEqualTo(2);
        assertThat(matchedBy(item(recoveredItems, e1))).containsExactly("FTS", "TRGM", "VECTOR");
        assertThat(matchedBy(item(recoveredItems, e2))).containsExactly("FTS", "TRGM");
        assertThat(GEMINI.requestCount()).isEqualTo(3);
        List<AiUsageLedgerRecord> allRows = ledger(owner);
        assertThat(allRows).hasSize(3);
        assertThat(allRows).extracting(AiUsageLedgerRecord::getStatus)
            .containsExactlyInAnyOrder("ERROR", "ERROR", "SUCCESS");
        assertLookup(allRows.stream().filter(row -> "SUCCESS".equals(row.getStatus())).findFirst().orElseThrow(),
            owner, "SUCCESS");
    }

    @Test
    void skipsVectorBranchAndRecordsErrorWhenEmbeddingTimesOut() {
        Session owner = devLogin("search_timeout_owner");
        UUID campaignId = campaign(owner);
        UUID e1 = insertLore(campaignId, fixed(6, 1), "LOCATION", "Таверна «Пьяный гном»", "Здесь подают эль.",
            List.of(), false, unit(0));

        GEMINI.respondAfter(Duration.ofSeconds(2));
        long startNanos = System.nanoTime();
        JsonNode page = search(owner, campaignId, "?q={q}", "таверна");
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        List<JsonNode> items = items(page);
        assertThat(page.required("total").intValue()).isOne();
        assertThat(itemIds(items)).containsExactly(e1.toString());
        assertThat(matchedBy(items.getFirst())).containsExactly("FTS", "TRGM");
        assertThat(score(items.getFirst())).isCloseTo(2.0 / 61, within(1e-9));
        assertThat(elapsedMs).isGreaterThanOrEqualTo(800L);
        assertThat(GEMINI.requestCount()).isOne();
        List<AiUsageLedgerRecord> ledger = ledger(owner);
        assertThat(ledger).hasSize(1);
        assertLookup(ledger.getFirst(), owner, "ERROR");
        assertThat(ledger.getFirst().getLatencyMs()).isGreaterThanOrEqualTo(800);
    }

    @Test
    void appliesEntryTypeAndTagFiltersToEveryBranch() {
        Session owner = devLogin("search_filter_owner");
        UUID campaignId = campaign(owner);
        UUID n1 = insertLore(campaignId, fixed(7, 1), "NPC", "Страж ворот", "Древний камень.",
            List.of("city"), false, unit(0));
        UUID l1 = insertLore(campaignId, fixed(7, 2), "LOCATION", "Страж-башня", "Высокая башня.",
            List.of("city"), true, unit(0));
        UUID n2 = insertLore(campaignId, fixed(7, 3), "NPC", "Страж леса", "Тёмный лес.",
            List.of("forest"), false, unit(0));

        JsonNode byType = search(owner, campaignId, "?q={q}&entryType=LOCATION", "страж");
        assertThat(byType.required("total").intValue()).isOne();
        List<JsonNode> typeItems = items(byType);
        assertThat(itemIds(typeItems)).containsExactly(l1.toString());
        assertThat(matchedBy(typeItems.getFirst())).containsExactly("FTS", "TRGM", "VECTOR");
        assertThat(score(typeItems.getFirst())).isCloseTo(3.0 / 61, within(1e-9));
        assertThat(typeItems.getFirst().required("pinned").booleanValue()).isTrue();

        // Tag is normalized (trim + lowercase) before it is applied to every branch.
        JsonNode byTag = search(owner, campaignId, "?q={q}&tag={t}", "страж", "  CiTY ");
        assertThat(byTag.required("total").intValue()).isEqualTo(2);
        List<JsonNode> tagItems = items(byTag);
        assertThat(itemIds(tagItems)).containsExactlyInAnyOrder(n1.toString(), l1.toString());
        assertThat(tagItems).allSatisfy(item -> assertThat(matchedBy(item))
            .containsExactly("FTS", "TRGM", "VECTOR"));

        JsonNode byTypeAndTag = search(owner, campaignId, "?q={q}&entryType=NPC&tag=city", "страж");
        assertThat(byTypeAndTag.required("total").intValue()).isOne();
        List<JsonNode> combinedItems = items(byTypeAndTag);
        assertThat(itemIds(combinedItems)).containsExactly(n1.toString());
        assertThat(matchedBy(combinedItems.getFirst())).containsExactly("FTS", "TRGM", "VECTOR");
        assertThat(score(combinedItems.getFirst())).isCloseTo(3.0 / 61, within(1e-9));

        JsonNode byForest = search(owner, campaignId, "?q={q}&tag=forest", "страж");
        assertThat(itemIds(items(byForest))).containsExactly(n2.toString());

        assertThat(GEMINI.requestCount()).isEqualTo(4);
        List<AiUsageLedgerRecord> ledger = ledger(owner);
        assertThat(ledger).hasSize(4);
        assertThat(ledger).allSatisfy(row -> assertLookup(row, owner, "SUCCESS"));
    }

    @Test
    void isolatesCampaignsAndOwners() {
        Session ownerA = devLogin("search_iso_owner_a");
        Session ownerB = devLogin("search_iso_owner_b");
        UUID campaignA = campaign(ownerA);
        UUID campaignB = campaign(ownerB);
        UUID a1 = insertLore(campaignA, fixed(8, 1), "LOCATION", "Страж ворот", "Древний камень.",
            List.of(), false, unit(0));
        UUID b1 = insertLore(campaignB, fixed(8, 2), "LOCATION", "Страж ворот", "Древний камень.",
            List.of(), false, unit(0));
        UUID unknownCampaign = fixed(8, 99);

        JsonNode foreign = searchProblem(ownerA, campaignB, "?q={q}", 404, "страж");
        assertThat(foreign.required("detail").asString()).isEqualTo("Campaign not found");
        JsonNode unknown = searchProblem(ownerA, unknownCampaign, "?q={q}", 404, "страж");
        assertThat(unknown.required("detail").asString()).isEqualTo("Campaign not found");
        assertThat(GEMINI.requestCount()).isZero();
        assertThat(ledger(ownerA)).isEmpty();
        assertThat(ledger(ownerB)).isEmpty();

        JsonNode pageA = search(ownerA, campaignA, "?q={q}", "страж");
        assertThat(pageA.required("total").intValue()).isOne();
        assertThat(itemIds(items(pageA))).containsExactly(a1.toString());
        assertThat(GEMINI.requestCount()).isOne();
        assertLookup(ledger(ownerA).getFirst(), ownerA, "SUCCESS");

        JsonNode pageB = search(ownerB, campaignB, "?q={q}", "страж");
        assertThat(pageB.required("total").intValue()).isOne();
        assertThat(itemIds(items(pageB))).containsExactly(b1.toString());
        assertThat(GEMINI.requestCount()).isEqualTo(2);
        assertLookup(ledger(ownerB).getFirst(), ownerB, "SUCCESS");

        searchProblem(ownerB, campaignA, "?q={q}", 404, "страж");
        assertThat(GEMINI.requestCount()).isEqualTo(2);
        assertThat(ledger(ownerB)).hasSize(1);
    }

    @Test
    void buildsPlainSnippetOfAtMost240CharsAndValidatesQuery() {
        Session owner = devLogin("search_snippet_owner");
        UUID campaignId = campaign(owner);
        UUID longContent = insertLore(campaignId, fixed(10, 1), "LOCATION", "Порт",
            "<p>Вступление.</p>\n\n" + "а".repeat(400) + "\n<b>Маяк</b> " + "б".repeat(400),
            List.of(), false, null);
        UUID titleOnly = insertLore(campaignId, fixed(10, 2), "LOCATION", "Маяк на скале", "",
            List.of(), false, null);
        UUID titleWithLongContent = insertLore(campaignId, fixed(10, 3), "LOCATION", "Древний маяк",
            "х".repeat(300), List.of(), false, null);
        UUID fallbackStart = insertLore(campaignId, fixed(10, 4), "LOCATION", "Площадь",
            "У ворот стоит стража.\n\n" + "д".repeat(400), List.of(), false, null);
        UUID longTitle = insertLore(campaignId, fixed(10, 5), "LOCATION", "Маяк " + "т".repeat(300), "",
            List.of(), false, null);

        JsonNode page = search(owner, campaignId, "?q={q}", "маяк");
        List<JsonNode> items = items(page);
        assertThat(items).allSatisfy(item ->
            assertThat(item.required("snippet").asString()).hasSizeLessThanOrEqualTo(240));

        JsonNode contentItem = item(items, longContent);
        assertThat(matchedBy(contentItem)).containsExactly("FTS");
        String snippet = contentItem.required("snippet").asString();
        assertThat(snippet).hasSize(240);
        assertThat(snippet).doesNotContain("<", ">", "\n", "\r", "  ", "Вступление");
        assertThat(snippet.toLowerCase(Locale.ROOT)).contains("маяк");

        assertThat(item(items, titleOnly).required("snippet").asString()).isEqualTo("Маяк на скале");
        assertThat(item(items, titleWithLongContent).required("snippet").asString()).isEqualTo("Древний маяк");
        String longTitleSnippet = item(items, longTitle).required("snippet").asString();
        assertThat(longTitleSnippet).hasSize(240).startsWith("Маяк ");

        // Morphological match that is not a literal substring: window falls back to the content start.
        JsonNode fallback = search(owner, campaignId, "?q={q}", "ворота");
        List<JsonNode> fallbackItems = items(fallback);
        assertThat(itemIds(fallbackItems)).containsExactly(fallbackStart.toString());
        assertThat(matchedBy(fallbackItems.getFirst())).containsExactly("FTS");
        String fallbackSnippet = fallbackItems.getFirst().required("snippet").asString();
        assertThat(fallbackSnippet).hasSize(240).startsWith("У ворот стоит стража.").doesNotContain("\n", "<");

        // Validation runs on the same owner and campaign (no embeddings), so the ledger stays empty.
        UUID unknownCampaign = fixed(11, 99);

        assertBadRequest(owner, campaignId, "?q={q}", "q", "");
        assertBadRequest(owner, campaignId, "?q={q}", "q", "   ");
        assertBadRequest(owner, campaignId, "?q={q}", "q", "я".repeat(201));
        assertBadRequest(owner, campaignId, "?entryType=NPC", "q");
        assertBadRequest(owner, campaignId, "?q={q}&entryType=ITEM", "entryType", "страж");
        assertBadRequest(owner, campaignId, "?q={q}&entryType=", "entryType", "страж");
        assertBadRequest(owner, campaignId, "?q={q}&tag={t}", "tag", "страж", "  ");
        assertBadRequest(owner, campaignId, "?q={q}&tag={t}", "tag", "страж", "");
        assertBadRequest(owner, campaignId, "?q={q}&tag={t}", "tag", "страж", "a".repeat(51));
        assertBadRequest(owner, campaignId, "?q={q}&page=-1", "page", "страж");
        assertBadRequest(owner, campaignId, "?q={q}&size=0", "size", "страж");
        assertBadRequest(owner, campaignId, "?q={q}&size=101", "size", "страж");
        assertBadRequest(owner, campaignId, "?q={q}&size=x", "size", "страж");
        assertBadRequest(owner, campaignId, "?q={q}&page=x", "page", "страж");

        // q is validated before campaign ownership is checked.
        JsonNode blankOnForeign = searchProblem(owner, unknownCampaign, "?q={q}", 400, "   ");
        assertThat(blankOnForeign.required("errors").has("q")).isTrue();
        JsonNode validOnUnknown = searchProblem(owner, unknownCampaign, "?q={q}", 404, "страж");
        assertThat(validOnUnknown.required("detail").asString()).isEqualTo("Campaign not found");
        assertThat(GEMINI.requestCount()).isZero();
        assertThat(ledger(owner)).isEmpty();

        // Boundary: 200 chars after trimming whitespace are accepted.
        JsonNode padded = search(owner, campaignId, "?q={q}", "  " + "а".repeat(200) + "  ");
        assertThat(padded.required("total").intValue()).isZero();
        assertThat(padded.required("items").size()).isZero();
        assertThat(padded.required("page").intValue()).isZero();
        assertThat(padded.required("size").intValue()).isEqualTo(20);
        JsonNode exact = search(owner, campaignId, "?q={q}", "а".repeat(200));
        assertThat(exact.required("total").intValue()).isZero();
        assertThat(GEMINI.requestCount()).isZero();

        var unauthorized = http.get().uri(BASE + campaignId + "/lore/search?q=test")
            .retrieve().onStatus(code -> code.isError(), (req, res) -> {}).toBodilessEntity();
        assertThat(unauthorized.getStatusCode().value()).isEqualTo(401);
    }

    private void assertBadRequest(Session user, UUID campaignId, String queryTemplate, String field,
                                  Object... variables) {
        JsonNode problem = searchProblem(user, campaignId, queryTemplate, 400, variables);
        assertThat(problem.required("errors").has(field)).as(queryTemplate).isTrue();
        assertThat(problem.required("errors").required(field).asString()).isNotBlank();
    }

    private JsonNode search(Session user, UUID campaignId, String queryTemplate, Object... variables) {
        return response(json(user, GET, BASE + campaignId + "/lore/search" + queryTemplate, variables), 200);
    }

    private JsonNode searchProblem(Session user, UUID campaignId, String queryTemplate, int status,
                                   Object... variables) {
        return response(json(user, GET, BASE + campaignId + "/lore/search" + queryTemplate, variables), status);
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

    private void assertLookup(AiUsageLedgerRecord row, Session user, String status) {
        assertThat(row.getOperationType()).isEqualTo("LORE_LOOKUP");
        assertThat(row.getModel()).isEqualTo("gemini-embedding-001");
        assertThat(row.getPromptVersion()).isEqualTo("lore-search-v1");
        assertThat(row.getUserId()).isEqualTo(user.userId());
        assertThat(row.getPrepSessionId()).isNull();
        assertThat(row.getInputTokens()).isZero();
        assertThat(row.getOutputTokens()).isZero();
        assertThat(row.getAudioSeconds()).isEqualByComparingTo("0");
        assertThat(row.getLatencyMs()).isGreaterThanOrEqualTo(0);
        assertThat(row.getStatus()).isEqualTo(status);
        String raw = row.getMetadata().data();
        JsonNode metadata = JSON.readTree(raw);
        assertThat(metadata.size()).isOne();
        assertThat(metadata.required("schema_version").intValue()).isOne();
        assertThat(raw).doesNotContain("страж").doesNotContain("Страж").doesNotContain("таверна")
            .doesNotContain("Таверна").doesNotContain("маяк");
    }

    private List<AiUsageLedgerRecord> ledger(Session user) {
        return dsl.selectFrom(LEDGER).where(LEDGER.USER_ID.eq(user.userId()))
            .orderBy(LEDGER.CREATED_AT, LEDGER.ID).fetch();
    }

    private UUID campaign(Session user) {
        var response = json(user, POST, "/api/v1/campaigns").body(Map.of("title", "City"))
            .retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        return UUID.fromString(response.getBody().required("id").asString());
    }

    private UUID insertLore(UUID campaignId, UUID id, String entryType, String title, String content,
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
        return id;
    }

    private List<String> state(UUID campaignId) {
        List<String> rows = new ArrayList<>(dsl.select(L.ID, L.VERSION, L.PINNED, L.UPDATED_AT, L.EMBEDDING_MODEL,
                L.EMBEDDING_UPDATED_AT, L.TITLE, L.CONTENT)
            .from(L).where(L.CAMPAIGN_ID.eq(campaignId)).orderBy(L.ID)
            .fetch(row -> row.get(L.ID) + "|" + row.get(L.VERSION) + "|" + row.get(L.PINNED) + "|"
                + row.get(L.UPDATED_AT) + "|" + row.get(L.EMBEDDING_MODEL) + "|" + row.get(L.EMBEDDING_UPDATED_AT)
                + "|" + row.get(L.TITLE) + "|" + row.get(L.CONTENT)));
        dsl.selectFrom(Campaigns.CAMPAIGNS).where(Campaigns.CAMPAIGNS.ID.eq(campaignId)).fetchMaps()
            .forEach(map -> rows.add(map.toString()));
        return rows;
    }

    private int publicationCount() {
        return dsl.fetchCount(table(name("public", "event_publication")));
    }

    private static List<JsonNode> items(JsonNode page) {
        return page.required("items").valueStream().toList();
    }

    private static List<String> itemIds(List<JsonNode> items) {
        return items.stream().map(item -> item.required("entryId").asString()).toList();
    }

    private static List<String> matchedBy(JsonNode item) {
        return item.required("matchedBy").valueStream().map(JsonNode::asString).toList();
    }

    private static double score(JsonNode item) {
        return item.required("score").asDouble();
    }

    private static JsonNode item(List<JsonNode> items, UUID id) {
        return items.stream().filter(item -> item.required("entryId").asString().equals(id.toString()))
            .findFirst().orElseThrow(() -> new AssertionError("Missing item " + id));
    }

    private static float[] unit(int index) {
        float[] vector = new float[768];
        vector[index] = 1.0f;
        return vector;
    }

    /** Stable ids: the last 12 hex digits encode {@code index}, so UUID ascending matches index ascending. */
    private static UUID fixed(long group, long index) {
        return new UUID(group, index);
    }
}