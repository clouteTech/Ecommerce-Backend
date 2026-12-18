package com.shop.catalog.api;

import com.shop.catalog.domain.Docs.*;
import com.shop.catalog.domain.repo.*;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

/** Service-to-service lookups (inventory, cart, orders). Internal key required; not routed by the Gateway. */
@RestController
@RequestMapping("/api/internal/catalog")
public class InternalCatalogController {
    public record SkuInfo(String sku, String variantId, String productId, String productTitle, String sellerId, String categoryId, String productStatus, String variantStatus,
                          BigDecimal price, String currency, String primaryImageId, Map<String, String> attributes, String taxClass) {}

    private final VariantRepository variants; private final ProductRepository products; private final OfferRepository offers; private final ImageRepository images; private final CategoryRepository categories;
    public InternalCatalogController(VariantRepository variants, ProductRepository products, OfferRepository offers, ImageRepository images, CategoryRepository categories) { this.categories = categories; this.variants = variants; this.products = products; this.offers = offers; this.images = images; }

    public record ProductBrief(String id, String title, String brand, String status, java.math.BigDecimal minPrice, String primaryImageId, String sellerId) {}

    public record SearchDoc(String id, String title, String description, String brand, String categoryId, java.util.List<String> categoryPath, BigDecimal price, String sellerId, String status, String primaryImageId, double ratingAvg, int ratingCount, java.time.Instant createdAt) {}

    /** Documents for the search index. Category path = the category and all its ancestors, so a parent category filter finds children. */
    @GetMapping("/search-docs")
    public List<SearchDoc> searchDocs(@RequestParam(required = false) String ids, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "100") int size) {
        List<Product> ps = ids != null && !ids.isBlank() ? products.findAllById(Arrays.stream(ids.split(",")).map(String::trim).filter(s -> !s.isEmpty()).limit(100).toList()) : products.findAll(org.springframework.data.domain.PageRequest.of(Math.max(page, 0), Math.min(size, 200))).getContent();
        Map<String, String> parent = new HashMap<>(); categories.findAll().forEach(c -> parent.put(c.getId(), c.getParentId()));
        Map<String, String> primary = images.findByProductIdIn(ps.stream().map(Product::getId).toList()).stream().filter(Image::isPrimary).collect(Collectors.toMap(Image::getProductId, Image::getId, (a, b) -> a));
        return ps.stream().map(p -> { List<String> path = new ArrayList<>(); String c = p.getCategoryId(); Set<String> seen = new HashSet<>(); while (c != null && seen.add(c)) { path.add(c); c = parent.get(c); }
            return new SearchDoc(p.getId(), p.getTitle(), p.getDescription(), p.getBrand(), p.getCategoryId(), path, p.getMinPrice(), p.getSellerId(), p.getStatus(), primary.get(p.getId()), p.getRatingAvg(), p.getRatingCount(), p.getCreatedAt()); }).toList();
    }

    @GetMapping("/published-count") public Map<String, Long> publishedCount() { return Map.of("published", products.countByStatus("PUBLISHED")); }

    @GetMapping("/products")
    public List<ProductBrief> productsByIds(@RequestParam String ids) {
        List<String> list = Arrays.stream(ids.split(",")).map(String::trim).filter(s -> !s.isEmpty()).limit(100).toList();
        Map<String, String> primary = images.findByProductIdIn(list).stream().filter(Image::isPrimary).collect(Collectors.toMap(Image::getProductId, Image::getId, (a, b) -> a));
        return products.findAllById(list).stream().map(p -> new ProductBrief(p.getId(), p.getTitle(), p.getBrand(), p.getStatus(), p.getMinPrice(), primary.get(p.getId()), p.getSellerId())).toList();
    }

    @GetMapping("/skus")
    public List<SkuInfo> skus(@RequestParam String skus) {
        List<String> codes = Arrays.stream(skus.split(",")).map(s -> s.trim().toUpperCase()).filter(s -> !s.isEmpty()).limit(100).toList();
        List<Variant> vs = codes.stream().map(variants::findBySku).flatMap(Optional::stream).toList();
        Map<String, Product> ps = products.findAllById(vs.stream().map(Variant::getProductId).collect(Collectors.toSet())).stream().collect(Collectors.toMap(Product::getId, p -> p));
        Map<String, Offer> os = offers.findByProductIdIn(ps.keySet()).stream().collect(Collectors.toMap(Offer::getVariantId, o -> o, (a, b) -> a));
        Map<String, String> primary = images.findByProductIdIn(ps.keySet()).stream().filter(Image::isPrimary).collect(Collectors.toMap(Image::getProductId, Image::getId, (a, b) -> a));
        List<SkuInfo> out = new ArrayList<>();
        for (Variant v : vs) {
            Product p = ps.get(v.getProductId()); if (p == null) continue; Offer o = os.get(v.getId());
            out.add(new SkuInfo(v.getSku(), v.getId(), p.getId(), p.getTitle(), p.getSellerId(), p.getCategoryId(), p.getStatus(), v.getStatus(),
                    o != null && "ACTIVE".equals(o.getStatus()) ? o.getPrice() : null, o == null ? "INR" : o.getCurrency(), primary.get(p.getId()), v.getAttributes(), p.getTaxClass() == null ? "STANDARD" : p.getTaxClass()));
        }
        return out;
    }
}
