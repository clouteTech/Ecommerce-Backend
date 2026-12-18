package com.shop.search.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.search.config.AppProps;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** OpenSearch is simulated by WireMock (no production search cluster is ever contacted); the catalogue and authorization services are Mockito mocks. */
class SearchServiceTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static WireMockServer os;
    InternalClient catalog = mock(InternalClient.class), authz = mock(InternalClient.class);
    SearchService svc;
    final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @BeforeAll static void startOpenSearch() { os = new WireMockServer(options().dynamicPort()); os.start(); }
    @AfterAll static void stopOpenSearch() { os.stop(); }

    @BeforeEach
    void setUp() {
        os.resetAll();
        AppProps props = new AppProps("unused-secret-unused-secret-unused-1", 900, "internal-key-0123456789", "http://127.0.0.1:1", "http://127.0.0.1:1", "http://localhost:" + os.port(), "products_search");
        svc = new SearchService(props, JSON, catalog, authz, "");
        when(authz.post(anyString(), any(), eq(SearchService.Decision.class))).thenReturn(new SearchService.Decision(true, "ok", "p"));
    }

    private static final String EMPTY_HITS = "{\"hits\":{\"total\":{\"value\":0},\"hits\":[]},\"aggregations\":{\"brands\":{\"buckets\":[]}}}";

    private JsonNode lastSearchBody() throws Exception {
        List<LoggedRequest> reqs = os.findAll(postRequestedFor(urlEqualTo("/products_search/_search")));
        assertFalse(reqs.isEmpty(), "a search request must have been sent");
        return JSON.readTree(reqs.get(reqs.size() - 1).getBodyAsString());
    }

    private void searchReturns(String body) { os.stubFor(post(urlEqualTo("/products_search/_search")).willReturn(okJson(body))); }

    // ---- query building ----

    @Test
    void everySearchIsRestrictedToPublishedProducts() throws Exception {
        searchReturns(EMPTY_HITS);
        svc.search(null, null, null, null, null, null, 0, 12);
        JsonNode body = lastSearchBody();
        assertEquals("PUBLISHED", body.at("/query/bool/filter/0/term/status").asText());
        assertTrue(body.at("/query/bool/must/0/match_all").isObject(), "no text means match everything");
        assertEquals("createdAt", body.at("/sort/0").fieldNames().next(), "without text the newest come first");
    }

    @Test
    void textSearchIsFuzzyAcrossTitleBrandAndDescriptionAndSortsByRelevance() throws Exception {
        searchReturns(EMPTY_HITS);
        svc.search("  red mug ", null, null, null, null, null, 0, 12);
        JsonNode body = lastSearchBody();
        JsonNode mm = body.at("/query/bool/must/0/multi_match");
        assertEquals("red mug", mm.get("query").asText(), "the text is trimmed");
        assertEquals("AUTO", mm.get("fuzziness").asText());
        assertEquals("title^3", mm.get("fields").get(0).asText());
        assertEquals("_score", body.at("/sort/0").fieldNames().next());
    }

    @Test
    void filtersAreAppliedAsExactTermsAndPriceRange() throws Exception {
        searchReturns(EMPTY_HITS);
        svc.search("x", "cat-9", "Acme", 100.0, 500.5, "price_asc", 0, 12);
        JsonNode filter = lastSearchBody().at("/query/bool/filter");
        assertEquals("cat-9", filter.get(1).at("/term/categoryPath").asText());
        assertEquals("Acme", filter.get(2).at("/term/brand").asText());
        assertEquals(100.0, filter.get(3).at("/range/price/gte").asDouble());
        assertEquals(500.5, filter.get(3).at("/range/price/lte").asDouble());
    }

    @Test
    void onlyAMinimumOrOnlyAMaximumPriceIsSupported() throws Exception {
        searchReturns(EMPTY_HITS);
        svc.search(null, null, null, 10.0, null, null, 0, 12);
        JsonNode r1 = lastSearchBody().at("/query/bool/filter/1/range/price");
        assertTrue(r1.has("gte"));
        assertFalse(r1.has("lte"));
        os.resetRequests();
        svc.search(null, null, null, null, 99.0, null, 0, 12);
        JsonNode r2 = lastSearchBody().at("/query/bool/filter/1/range/price");
        assertFalse(r2.has("gte"));
        assertTrue(r2.has("lte"));
    }

    @Test
    void blankFiltersAreIgnored() throws Exception {
        searchReturns(EMPTY_HITS);
        svc.search("  ", " ", "", null, null, "", 0, 12);
        assertEquals(1, lastSearchBody().at("/query/bool/filter").size(), "only the PUBLISHED filter remains");
    }

    @Test
    void sortOptionsMapToTheRightFields() throws Exception {
        searchReturns(EMPTY_HITS);
        Map<String, String> expected = Map.of("price_asc", "price", "price_desc", "price", "rating", "ratingAvg", "newest", "createdAt");
        for (var e : expected.entrySet()) {
            os.resetRequests();
            svc.search(null, null, null, null, null, e.getKey(), 0, 12);
            assertEquals(e.getValue(), lastSearchBody().at("/sort/0").fieldNames().next(), e.getKey());
        }
        os.resetRequests();
        svc.search(null, null, null, null, null, "price_desc", 0, 12);
        assertEquals("desc", lastSearchBody().at("/sort/0/price/order").asText());
        os.resetRequests();
        svc.search(null, null, null, null, null, "nonsense", 0, 12);
        assertEquals("createdAt", lastSearchBody().at("/sort/0").fieldNames().next(), "an unknown sort falls back to the default");
    }

    @Test
    void pageSizeAndOffsetBoundaries() throws Exception {
        searchReturns(EMPTY_HITS);
        svc.search(null, null, null, null, null, null, 3, 20);
        JsonNode b = lastSearchBody();
        assertEquals(60, b.get("from").asInt());
        assertEquals(20, b.get("size").asInt());
        os.resetRequests();
        svc.search(null, null, null, null, null, null, -4, 0);
        b = lastSearchBody();
        assertEquals(0, b.get("from").asInt(), "a negative page is page 0");
        assertEquals(1, b.get("size").asInt(), "size 0 is raised to 1");
        os.resetRequests();
        svc.search(null, null, null, null, null, null, 0, 100000);
        assertEquals(60, lastSearchBody().get("size").asInt(), "size is capped at 60");
    }

    @Test
    void userTextCannotInjectQueryStructure() throws Exception {
        searchReturns(EMPTY_HITS);
        String evil = "x\"}}],\"filter\":[],\"x\":{\"";
        svc.search(evil, null, null, null, null, null, 0, 12);
        JsonNode b = lastSearchBody();
        assertEquals(evil.trim(), b.at("/query/bool/must/0/multi_match/query").asText());
        assertEquals("PUBLISHED", b.at("/query/bool/filter/0/term/status").asText(), "the mandatory filter survives");
    }

    // ---- response mapping ----

    @Test
    void hitsAreMappedToStorefrontItemsWithPagingAndBrandFacets() throws Exception {
        searchReturns("{\"hits\":{\"total\":{\"value\":25},\"hits\":[{\"_source\":{\"id\":\"p1\",\"title\":\"Red Mug\",\"brand\":\"Acme\",\"categoryId\":\"c1\",\"price\":199.5,\"sellerId\":\"s1\",\"status\":\"PUBLISHED\",\"ratingAvg\":4.5,\"ratingCount\":10}},"
                + "{\"_source\":{\"id\":\"p2\",\"title\":\"No Price\",\"categoryId\":\"c1\",\"sellerId\":\"s1\",\"status\":\"PUBLISHED\"}}]},\"aggregations\":{\"brands\":{\"buckets\":[{\"key\":\"Acme\"},{\"key\":\"Zed\"}]}}}");
        Map<String, Object> r = svc.search("mug", null, null, null, null, null, 1, 10);
        assertEquals(25L, r.get("total"));
        assertEquals(3, r.get("totalPages"));
        assertEquals(1, r.get("page"));
        assertEquals(10, r.get("size"));
        assertEquals(List.of("Acme", "Zed"), r.get("brands"));
        List<?> items = (List<?>) r.get("items");
        assertEquals(2, items.size());
        Map<?, ?> first = (Map<?, ?>) items.get(0);
        assertEquals("p1", first.get("id"));
        assertEquals(new java.math.BigDecimal("199.5"), first.get("minPrice"));
        assertEquals(4.5, first.get("ratingAvg"));
        assertNull(((Map<?, ?>) items.get(1)).get("minPrice"), "a product without a price has no price, not zero");
        assertNull(((Map<?, ?>) items.get(1)).get("brand"));
    }

    @Test
    void noMatchesIsAnEmptyPageNotAnError() {
        searchReturns(EMPTY_HITS);
        Map<String, Object> r = svc.search("zzzz", null, null, null, null, null, 0, 12);
        assertEquals(0L, r.get("total"));
        assertEquals(0, r.get("totalPages"));
        assertTrue(((List<?>) r.get("items")).isEmpty());
    }

    @Test
    void anUnavailableSearchEngineIs503WithAClearCode() {
        os.stubFor(post(urlEqualTo("/products_search/_search")).willReturn(serverError()));
        ApiException e = assertThrows(ApiException.class, () -> svc.search("a", null, null, null, null, null, 0, 12));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.status());
        assertEquals("SEARCH_UNAVAILABLE", e.code());
    }

    @Test
    void aSearchEngineThatDropsTheConnectionIs503() {
        os.stubFor(post(urlEqualTo("/products_search/_search")).willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));
        assertEquals("SEARCH_UNAVAILABLE", assertThrows(ApiException.class, () -> svc.search("a", null, null, null, null, null, 0, 12)).code());
    }

    // ---- suggestions ----

    @Test
    void suggestionsNeedAtLeastTwoCharactersAndDoNotCallTheEngine() {
        assertTrue(svc.suggest(null).isEmpty());
        assertTrue(svc.suggest("a").isEmpty());
        assertTrue(svc.suggest(" a ").isEmpty());
        os.verify(0, postRequestedFor(urlMatching(".*")));
    }

    @Test
    void suggestionsAreDeduplicatedKeepingOrder() {
        searchReturns("{\"hits\":{\"hits\":[{\"_source\":{\"title\":\"Red Mug\"}},{\"_source\":{\"title\":\"Red Mug\"}},{\"_source\":{\"title\":\"Red Mat\"}}]}}");
        assertEquals(List.of("Red Mug", "Red Mat"), svc.suggest("red"));
    }

    @Test
    void suggestionTextWithQuotesIsEscapedIntoValidJson() throws Exception {
        searchReturns("{\"hits\":{\"hits\":[]}}");
        svc.suggest("a\"b\\c");
        JsonNode b = lastSearchBody();
        assertEquals("a\"b\\c", b.at("/query/bool/must/0/match/title.auto/query").asText());
        assertEquals("PUBLISHED", b.at("/query/bool/filter/0/term/status").asText());
        assertEquals(8, b.get("size").asInt());
    }

    @Test
    void suggestionFailureIs503() {
        os.stubFor(post(urlEqualTo("/products_search/_search")).willReturn(serverError()));
        assertEquals("SEARCH_UNAVAILABLE", assertThrows(ApiException.class, () -> svc.suggest("red")).code());
    }

    // ---- indexing ----

    private JsonNode docs(String json) throws Exception { return JSON.readTree(json); }

    @Test
    void publishedProductsAreIndexedAndEverythingElseIsRemoved() throws Exception {
        os.stubFor(post(urlPathEqualTo("/products_search/_bulk")).willReturn(okJson("{\"errors\":false,\"items\":[]}")));
        int n = svc.apply(docs("[{\"id\":\"p1\",\"title\":\"A\",\"status\":\"PUBLISHED\",\"categoryId\":\"c\",\"sellerId\":\"s\"},{\"id\":\"p2\",\"title\":\"B\",\"status\":\"UNPUBLISHED\"},{\"id\":\"p3\",\"status\":\"DRAFT\"}]"));
        assertEquals(1, n, "only published products count as indexed");
        String body = os.findAll(postRequestedFor(urlPathEqualTo("/products_search/_bulk"))).get(0).getBodyAsString();
        String[] lines = body.split("\n");
        assertEquals("{\"index\":{\"_id\":\"p1\"}}", lines[0]);
        assertEquals("A", JSON.readTree(lines[1]).get("title").asText());
        assertEquals("{\"delete\":{\"_id\":\"p2\"}}", lines[2]);
        assertEquals("{\"delete\":{\"_id\":\"p3\"}}", lines[3]);
        os.verify(postRequestedFor(urlPathEqualTo("/products_search/_bulk")).withQueryParam("refresh", equalTo("wait_for")));
    }

    @Test
    void anEmptyBatchDoesNotCallTheEngine() throws Exception {
        assertEquals(0, svc.apply(docs("[]")));
        os.verify(0, postRequestedFor(urlMatching(".*")));
    }

    @Test
    void aBulkErrorOtherThanNotFoundIsReportedButMissingDeletesAreFine() throws Exception {
        os.stubFor(post(urlPathEqualTo("/products_search/_bulk")).willReturn(okJson("{\"errors\":true,\"items\":[{\"delete\":{\"_id\":\"p2\",\"status\":404}}]}")));
        assertDoesNotThrow(() -> svc.apply(docs("[{\"id\":\"p2\",\"status\":\"UNPUBLISHED\"}]")), "deleting something that was never indexed is not an error");
        os.stubFor(post(urlPathEqualTo("/products_search/_bulk")).willReturn(okJson("{\"errors\":true,\"items\":[{\"index\":{\"_id\":\"p1\",\"status\":400,\"error\":{\"reason\":\"mapper_parsing_exception\"}}}]}")));
        assertThrows(RuntimeException.class, () -> svc.apply(docs("[{\"id\":\"p1\",\"title\":\"A\",\"status\":\"PUBLISHED\"}]")));
    }

    @Test
    void documentConversionKeepsOnlyTheIndexedFields() throws Exception {
        var doc = svc.toDoc(docs("{\"id\":\"p9\",\"title\":\"T\",\"description\":null,\"brand\":null,\"categoryId\":\"c\",\"categoryPath\":[\"root\",\"c\"],\"price\":10.5,\"sellerId\":\"s\",\"status\":\"PUBLISHED\",\"internalNote\":\"secret\",\"ratingAvg\":3.5,\"ratingCount\":2}"));
        assertEquals("p9", doc.get("id").asText());
        assertEquals("", doc.get("description").asText(), "a missing description is an empty string");
        assertFalse(doc.has("brand"), "a null brand is left out so it is not indexed as 'null'");
        assertFalse(doc.has("internalNote"), "unknown catalogue fields never reach the search index");
        assertEquals(2, doc.get("categoryPath").size());
        assertEquals(10.5, doc.get("price").asDouble());
    }

    // ---- index management ----

    @Test
    void anExistingIndexIsNotRecreated() {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        svc.ensureIndex();
        os.verify(0, putRequestedFor(urlMatching(".*")));
    }

    @Test
    void aMissingIndexIsCreatedWithTheMapping() throws Exception {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(notFound()));
        os.stubFor(put(urlEqualTo("/products_search")).willReturn(okJson("{\"acknowledged\":true}")));
        svc.ensureIndex();
        JsonNode body = JSON.readTree(os.findAll(putRequestedFor(urlEqualTo("/products_search"))).get(0).getBodyAsString());
        assertEquals("keyword", body.at("/mappings/properties/brand/type").asText());
        assertFalse(body.at("/mappings/properties/brand").has("normalizer"), "the placeholder normalizer is stripped before sending");
        assertEquals("scaled_float", body.at("/mappings/properties/price/type").asText());
    }

    @Test
    void indexCreationFailureIs503() {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(notFound()));
        os.stubFor(put(urlEqualTo("/products_search")).willReturn(serverError()));
        assertEquals("SEARCH_UNAVAILABLE", assertThrows(ApiException.class, svc::ensureIndex).code());
    }

    // ---- events ----

    private EventEnvelope event(String type, String data) throws Exception {
        return new EventEnvelope(UUID.randomUUID(), type, 1, Instant.now(), "catalog-service", UUID.randomUUID().toString(), JSON.readTree(data));
    }

    @Test
    void unrelatedEventsAndEventsWithoutAProductIdAreIgnored() throws Exception {
        svc.onEvent(event("OrderCreated", "{\"productId\":\"p1\"}"));
        svc.onEvent(event("ProductPublished", "{}"));
        svc.onEvent(event("ProductPublished", "{\"productId\":null}"));
        os.verify(0, postRequestedFor(urlMatching(".*")));
        org.mockito.Mockito.verifyNoInteractions(catalog);
    }

    @Test
    void aProductEventRefreshesJustThatProduct() throws Exception {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        os.stubFor(post(urlPathEqualTo("/products_search/_bulk")).willReturn(okJson("{\"errors\":false,\"items\":[]}")));
        when(catalog.get(eq("/api/internal/catalog/search-docs?ids=p1"), eq(JsonNode.class))).thenReturn(docs("[{\"id\":\"p1\",\"title\":\"A\",\"status\":\"UNPUBLISHED\"}]"));
        svc.onEvent(event("ProductUnpublished", "{\"productId\":\"p1\"}"));
        String body = os.findAll(postRequestedFor(urlPathEqualTo("/products_search/_bulk"))).get(0).getBodyAsString();
        assertTrue(body.contains("{\"delete\":{\"_id\":\"p1\"}}"));
    }

    @Test
    void aFailedEventUpdateIsRethrownSoTheConsumerCanRetryAndRecordedInStatus() throws Exception {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        when(catalog.get(anyString(), eq(JsonNode.class))).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "Catalogue service is unavailable"));
        assertThrows(ApiException.class, () -> svc.onEvent(event("ProductPublished", "{\"productId\":\"p1\"}")));
        os.stubFor(get(urlEqualTo("/products_search/_count")).willReturn(okJson("{\"count\":0}")));
        when(catalog.get(eq("/api/internal/catalog/published-count"), eq(JsonNode.class))).thenReturn(docs("{\"published\":0}"));
        assertEquals("Catalogue service is unavailable", svc.status(admin).get("lastError"));
    }

    // ---- reindex / reconcile ----

    @Test
    void reindexClearsTheIndexAndLoadsEveryCataloguePageUntilAShortPage() throws Exception {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        os.stubFor(post(urlPathEqualTo("/products_search/_delete_by_query")).willReturn(okJson("{}")));
        os.stubFor(post(urlPathEqualTo("/products_search/_bulk")).willReturn(okJson("{\"errors\":false,\"items\":[]}")));
        StringBuilder full = new StringBuilder("[");
        for (int i = 0; i < 100; i++) full.append(i == 0 ? "" : ",").append("{\"id\":\"f").append(i).append("\",\"title\":\"T\",\"status\":\"PUBLISHED\"}");
        full.append("]");
        when(catalog.get(eq("/api/internal/catalog/search-docs?page=0&size=100"), eq(JsonNode.class))).thenReturn(docs(full.toString()));
        when(catalog.get(eq("/api/internal/catalog/search-docs?page=1&size=100"), eq(JsonNode.class))).thenReturn(docs("[{\"id\":\"last\",\"title\":\"T\",\"status\":\"PUBLISHED\"},{\"id\":\"hidden\",\"status\":\"DRAFT\"}]"));
        Map<String, Object> r = svc.reindex();
        assertEquals(101, r.get("indexed"), "100 + 1 published, the draft is not counted");
        os.verify(postRequestedFor(urlPathEqualTo("/products_search/_delete_by_query")));
        org.mockito.Mockito.verify(catalog, org.mockito.Mockito.never()).get(eq("/api/internal/catalog/search-docs?page=2&size=100"), eq(JsonNode.class));
        assertNotEquals("never", svc.status(admin).get("lastSync"));
    }

    @Test
    void reconcileDoesNothingWhenTheCountsMatchAndReindexesWhenTheyDiffer() throws Exception {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        os.stubFor(get(urlEqualTo("/products_search/_count")).willReturn(okJson("{\"count\":5}")));
        when(catalog.get(eq("/api/internal/catalog/published-count"), eq(JsonNode.class))).thenReturn(docs("{\"published\":5}"));
        svc.reconcile();
        os.verify(0, postRequestedFor(urlPathEqualTo("/products_search/_delete_by_query")));

        when(catalog.get(eq("/api/internal/catalog/published-count"), eq(JsonNode.class))).thenReturn(docs("{\"published\":6}"));
        os.stubFor(post(urlPathEqualTo("/products_search/_delete_by_query")).willReturn(okJson("{}")));
        when(catalog.get(eq("/api/internal/catalog/search-docs?page=0&size=100"), eq(JsonNode.class))).thenReturn(docs("[]"));
        svc.reconcile();
        os.verify(1, postRequestedFor(urlPathEqualTo("/products_search/_delete_by_query")));
    }

    @Test
    void reconcileNeverThrowsWhenSomethingIsDown() {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        os.stubFor(get(urlEqualTo("/products_search/_count")).willReturn(serverError()));
        assertDoesNotThrow(svc::reconcile);
    }

    // ---- admin ----

    @Test
    void adminOperationsRequireTheManagePlatformConfigPermission() {
        when(authz.post(anyString(), any(), eq(SearchService.Decision.class))).thenReturn(new SearchService.Decision(false, "no", "p"));
        ApiException e1 = assertThrows(ApiException.class, () -> svc.reindex(admin));
        ApiException e2 = assertThrows(ApiException.class, () -> svc.status(admin));
        assertEquals(HttpStatus.FORBIDDEN, e1.status());
        assertEquals("PERMISSION_DENIED", e2.code());
        os.verify(0, postRequestedFor(urlMatching(".*")));
    }

    @Test
    void statusReportsUpAndTheCounts() throws Exception {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        os.stubFor(get(urlEqualTo("/products_search/_count")).willReturn(okJson("{\"count\":42}")));
        when(catalog.get(eq("/api/internal/catalog/published-count"), eq(JsonNode.class))).thenReturn(docs("{\"published\":40}"));
        Map<String, Object> s = svc.status(admin);
        assertEquals("UP", s.get("opensearch"));
        assertEquals(42L, s.get("indexed"));
        assertEquals(40L, s.get("published"));
        assertEquals("products_search", s.get("index"));
    }

    @Test
    void statusStillAnswersWhenOpenSearchAndTheCatalogueAreDown() {
        os.stubFor(head(urlEqualTo("/products_search")).willReturn(ok()));
        os.stubFor(get(urlEqualTo("/products_search/_count")).willReturn(serverError()));
        when(catalog.get(anyString(), eq(JsonNode.class))).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", "down"));
        Map<String, Object> s = svc.status(admin);
        assertEquals("DOWN", s.get("opensearch"));
        assertEquals(-1, s.get("published"));
    }
}
