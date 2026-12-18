package com.shop.search.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shop.common.client.InternalClient;
import com.shop.common.event.EventConsumerRunner;
import com.shop.common.event.EventEnvelope;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.search.config.AppProps;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Product search on OpenSearch (index products_search). Only PUBLISHED products are indexed.
 * Kept in step by Kafka events (publish/unpublish/archive/price/rating), a startup + every-10-minute reconciliation (count mismatch => full reindex),
 * and a manual reindex for admins. If OpenSearch is down the storefront falls back to the catalogue's own listing.
 */
@Service
public class SearchService {
    private static final Logger log = LoggerFactory.getLogger(SearchService.class);
    private static final Set<String> PRODUCT_EVENTS = Set.of("ProductPublished", "ProductUnpublished", "ProductArchived", "ProductApproved", "ProductPriceChanged", "ProductRatingChanged", "ProductRejected", "ProductChangesRequested");
    private final RestClient os; private final InternalClient catalog, authz; private final AppProps props; private final ObjectMapper json; private final String bootstrap;
    private final AtomicReference<String> lastSync = new AtomicReference<>("never"), lastError = new AtomicReference<>(""); private EventConsumerRunner consumer;

    public SearchService(AppProps props, ObjectMapper json, @Qualifier("catalogClient") InternalClient catalog, @Qualifier("authzClient") InternalClient authz, @Value("${KAFKA_BOOTSTRAP:}") String bootstrap) {
        var f = new org.springframework.http.client.SimpleClientHttpRequestFactory(); f.setConnectTimeout(2000); f.setReadTimeout(8000);
        this.os = RestClient.builder().baseUrl(props.opensearchUrl()).requestFactory(f).defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE).build();
        this.props = props; this.json = json; this.catalog = catalog; this.authz = authz; this.bootstrap = bootstrap;
    }

    record Decision(boolean allowed, String reason, String policy) {}

    @PostConstruct void start() { consumer = new EventConsumerRunner(bootstrap, "search-service", json, this::onEvent).start(); }
    @PreDestroy void stop() { if (consumer != null) consumer.close(); }

    // ---- index management ----
    static final String MAPPING = """
            {"settings":{"number_of_shards":1,"number_of_replicas":0,"analysis":{"analyzer":{"autocomplete":{"type":"custom","tokenizer":"standard","filter":["lowercase","edge_ngram_filter"]}},"filter":{"edge_ngram_filter":{"type":"edge_ngram","min_gram":2,"max_gram":15}}}},
            "mappings":{"properties":{"id":{"type":"keyword"},"title":{"type":"text","fields":{"auto":{"type":"text","analyzer":"autocomplete","search_analyzer":"standard"},"raw":{"type":"keyword"}}},"description":{"type":"text"},
            "brand":{"type":"keyword","normalizer":null},"categoryId":{"type":"keyword"},"categoryPath":{"type":"keyword"},"price":{"type":"scaled_float","scaling_factor":100},"sellerId":{"type":"keyword"},"status":{"type":"keyword"},
            "primaryImageId":{"type":"keyword"},"ratingAvg":{"type":"float"},"ratingCount":{"type":"integer"},"createdAt":{"type":"date"}}}}""";

    boolean indexExists() { try { os.head().uri("/" + props.index()).retrieve().toBodilessEntity(); return true; } catch (Exception e) { return false; } }

    void ensureIndex() {
        if (indexExists()) return;
        try { os.put().uri("/" + props.index()).body(MAPPING.replace(",\"normalizer\":null", "")).retrieve().toBodilessEntity(); log.info("Created index {}", props.index()); }
        catch (Exception e) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "Search is unavailable"); }
    }

    ObjectNode toDoc(JsonNode d) {
        ObjectNode n = json.createObjectNode();
        n.put("id", d.path("id").asText()); n.put("title", d.path("title").asText()); n.put("description", d.path("description").asText("")); if (d.hasNonNull("brand")) n.put("brand", d.path("brand").asText());
        n.put("categoryId", d.path("categoryId").asText()); n.set("categoryPath", d.path("categoryPath")); if (d.hasNonNull("price")) n.set("price", d.path("price")); n.put("sellerId", d.path("sellerId").asText()); n.put("status", d.path("status").asText());
        if (d.hasNonNull("primaryImageId")) n.put("primaryImageId", d.path("primaryImageId").asText()); n.put("ratingAvg", d.path("ratingAvg").asDouble()); n.put("ratingCount", d.path("ratingCount").asInt()); if (d.hasNonNull("createdAt")) n.put("createdAt", d.path("createdAt").asText());
        return n;
    }

    /** Bulk-writes the given catalogue documents: published ones are indexed, everything else is removed. */
    int apply(JsonNode docs) {
        StringBuilder bulk = new StringBuilder(); int n = 0;
        for (JsonNode d : docs) {
            String id = d.path("id").asText();
            if ("PUBLISHED".equals(d.path("status").asText())) { bulk.append("{\"index\":{\"_id\":\"").append(id).append("\"}}\n").append(toDoc(d)).append('\n'); n++; }
            else bulk.append("{\"delete\":{\"_id\":\"").append(id).append("\"}}\n");
        }
        if (bulk.isEmpty()) return 0;
        JsonNode res = os.post().uri("/" + props.index() + "/_bulk?refresh=wait_for").body(bulk.toString()).retrieve().body(JsonNode.class);
        if (res != null && res.path("errors").asBoolean(false)) { for (JsonNode it : res.path("items")) { JsonNode op = it.has("index") ? it.get("index") : it.get("delete"); if (op != null && op.path("status").asInt() >= 400 && op.path("status").asInt() != 404) throw new IllegalStateException("Bulk item failed: " + op.path("error").toString()); } }
        return n;
    }

    public synchronized Map<String, Object> reindex() {
        ensureIndex();
        os.post().uri("/" + props.index() + "/_delete_by_query?refresh=true&conflicts=proceed").body("{\"query\":{\"match_all\":{}}}").retrieve().toBodilessEntity();
        int total = 0, page = 0;
        while (true) { JsonNode docs = catalog.get("/api/internal/catalog/search-docs?page=" + page + "&size=100", JsonNode.class); if (docs.isEmpty()) break; total += apply(docs); if (docs.size() < 100) break; page++; }
        lastSync.set(Instant.now().toString()); lastError.set(""); log.info("Reindexed {} published products", total);
        return Map.of("indexed", total, "at", lastSync.get());
    }

    void onEvent(EventEnvelope e) {
        if (!PRODUCT_EVENTS.contains(e.type())) return;
        String id = e.data().path("productId").asText(null); if (id == null) return;
        try { ensureIndex(); apply(catalog.get("/api/internal/catalog/search-docs?ids=" + id, JsonNode.class)); lastSync.set(Instant.now().toString()); }
        catch (RuntimeException ex) { lastError.set(ex.getMessage()); throw ex; } // consumer retries, then dead-letters
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 600_000)
    public void reconcile() {
        try {
            ensureIndex();
            long indexed = os.get().uri("/" + props.index() + "/_count").retrieve().body(JsonNode.class).path("count").asLong();
            long published = catalog.get("/api/internal/catalog/published-count", JsonNode.class).path("published").asLong();
            if (indexed != published) { log.warn("Search index has {} documents but the catalogue has {} published products: reindexing", indexed, published); reindex(); }
        } catch (RuntimeException e) { lastError.set(e.getMessage()); log.warn("Search reconcile skipped: {}", e.getMessage()); }
    }

    // ---- query ----
    public Map<String, Object> search(String q, String categoryId, String brand, Double min, Double max, String sort, int page, int size) {
        int s = Math.min(Math.max(size, 1), 60), p = Math.max(page, 0);
        ObjectNode body = json.createObjectNode(); body.put("from", p * s); body.put("size", s); body.put("track_total_hits", true);
        ObjectNode bool = body.putObject("query").putObject("bool"); ArrayNode must = bool.putArray("must"), filter = bool.putArray("filter");
        filter.addObject().putObject("term").put("status", "PUBLISHED");
        if (q != null && !q.isBlank()) { ObjectNode mm = must.addObject().putObject("multi_match"); mm.put("query", q.trim()); mm.put("fuzziness", "AUTO"); mm.putArray("fields").add("title^3").add("title.auto").add("brand^2").add("description"); } else must.addObject().putObject("match_all");
        if (categoryId != null && !categoryId.isBlank()) filter.addObject().putObject("term").put("categoryPath", categoryId);
        if (brand != null && !brand.isBlank()) filter.addObject().putObject("term").put("brand", brand);
        if (min != null || max != null) { ObjectNode r = filter.addObject().putObject("range").putObject("price"); if (min != null) r.put("gte", min); if (max != null) r.put("lte", max); }
        ArrayNode sorts = body.putArray("sort");
        switch (sort == null ? "" : sort) {
            case "price_asc" -> sorts.addObject().putObject("price").put("order", "asc").put("missing", "_last");
            case "price_desc" -> sorts.addObject().putObject("price").put("order", "desc").put("missing", "_last");
            case "rating" -> sorts.addObject().putObject("ratingAvg").put("order", "desc");
            case "newest" -> sorts.addObject().putObject("createdAt").put("order", "desc");
            default -> { if (q != null && !q.isBlank()) sorts.addObject().putObject("_score").put("order", "desc"); else sorts.addObject().putObject("createdAt").put("order", "desc"); }
        }
        body.putObject("aggs").putObject("brands").putObject("terms").put("field", "brand").put("size", 20);
        JsonNode res;
        try { res = os.post().uri("/" + props.index() + "/_search").body(body.toString()).retrieve().body(JsonNode.class); }
        catch (Exception e) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "Search is unavailable"); }
        List<Map<String, Object>> items = new ArrayList<>();
        for (JsonNode h : res.path("hits").path("hits")) { JsonNode d = h.path("_source"); Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.path("id").asText()); m.put("title", d.path("title").asText()); m.put("brand", d.path("brand").asText(null)); m.put("categoryId", d.path("categoryId").asText()); m.put("minPrice", d.hasNonNull("price") ? d.path("price").decimalValue() : null);
            m.put("primaryImageId", d.path("primaryImageId").asText(null)); m.put("ratingAvg", d.path("ratingAvg").asDouble()); m.put("ratingCount", d.path("ratingCount").asInt()); m.put("sellerId", d.path("sellerId").asText()); m.put("status", d.path("status").asText()); m.put("createdAt", d.path("createdAt").asText(null)); items.add(m); }
        long total = res.path("hits").path("total").path("value").asLong(); List<String> brands = new ArrayList<>(); for (JsonNode b : res.path("aggregations").path("brands").path("buckets")) brands.add(b.path("key").asText());
        return Map.of("items", items, "page", p, "size", s, "total", total, "totalPages", (int) Math.ceil(total / (double) s), "brands", brands);
    }

    public List<String> suggest(String q) {
        if (q == null || q.trim().length() < 2) return List.of();
        String body; try { body = "{\"size\":8,\"_source\":[\"title\"],\"query\":{\"bool\":{\"must\":[{\"match\":{\"title.auto\":{\"query\":" + json.writeValueAsString(q.trim()) + "}}}],\"filter\":[{\"term\":{\"status\":\"PUBLISHED\"}}]}}}"; } catch (Exception e) { return List.of(); }
        try { JsonNode res = os.post().uri("/" + props.index() + "/_search").body(body).retrieve().body(JsonNode.class); LinkedHashSet<String> out = new LinkedHashSet<>(); for (JsonNode h : res.path("hits").path("hits")) out.add(h.path("_source").path("title").asText()); return new ArrayList<>(out); }
        catch (Exception e) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "Search is unavailable"); }
    }

    // ---- admin ----
    void requireConfig(AuthUser u) { Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "MANAGE_PLATFORM_CONFIG", "context", Map.of()), Decision.class); if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_PLATFORM_CONFIG permission"); }
    public Map<String, Object> reindex(AuthUser u) { requireConfig(u); return reindex(); }
    public Map<String, Object> status(AuthUser u) {
        requireConfig(u); Map<String, Object> m = new LinkedHashMap<>(); m.put("index", props.index()); m.put("lastSync", lastSync.get()); m.put("lastError", lastError.get());
        try { m.put("opensearch", "UP"); m.put("indexed", indexExists() ? os.get().uri("/" + props.index() + "/_count").retrieve().body(JsonNode.class).path("count").asLong() : 0); } catch (Exception e) { m.put("opensearch", "DOWN"); m.put("indexed", 0); }
        try { m.put("published", catalog.get("/api/internal/catalog/published-count", JsonNode.class).path("published").asLong()); } catch (RuntimeException e) { m.put("published", -1); }
        return m;
    }
}
