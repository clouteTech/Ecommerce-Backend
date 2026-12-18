package com.shop.catalog.service;

import com.shop.catalog.domain.Docs.*;
import com.shop.catalog.domain.repo.*;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Catalogue rules: categories, attributes, seller product lifecycle, moderation and public browsing. */
@Service
public class CatalogService {
    static final Set<String> EDITABLE = Set.of("DRAFT", "CHANGES_REQUESTED");

    private final ProductRepository products; private final CategoryRepository categories; private final VariantRepository variants; private final ImageRepository images;
    private final AttributeRepository attributes; private final OfferRepository offers; private final ImageStorage storage; private final Downstream down; private final MongoTemplate mongo; private final com.shop.common.event.EventPublisher events;

    public CatalogService(ProductRepository products, CategoryRepository categories, VariantRepository variants, ImageRepository images, AttributeRepository attributes,
                          OfferRepository offers, ImageStorage storage, Downstream down, MongoTemplate mongo, com.shop.common.event.EventPublisher events) {
        this.events = events;
        this.products = products; this.categories = categories; this.variants = variants; this.images = images; this.attributes = attributes; this.offers = offers;
        this.storage = storage; this.down = down; this.mongo = mongo;
    }

    // ---- views ----------------------------------------------------------------------------------------------------------------
    public record ImageView(String id, boolean primary, int sortOrder) {}
    public record VariantView(Variant variant, Offer offer) {}
    public record ProductView(Product product, Category category, List<VariantView> variants, List<ImageView> images, List<Attribute> attributeDefinitions) {}
    public record ProductCard(String id, String title, String brand, String categoryId, BigDecimal minPrice, String primaryImageId, double ratingAvg, int ratingCount, String sellerId, String status, Instant createdAt) {}
    public record PageResult<T>(List<T> items, int page, int size, long total, int totalPages) {}

    ProductView view(Product p) {
        List<Variant> vs = variants.findByProductId(p.getId());
        Map<String, Offer> byVariant = offers.findByProductId(p.getId()).stream().collect(Collectors.toMap(Offer::getVariantId, o -> o, (a, b) -> a));
        List<ImageView> imgs = images.findByProductIdOrderBySortOrderAsc(p.getId()).stream().map(i -> new ImageView(i.getId(), i.isPrimary(), i.getSortOrder())).toList();
        Category c = categories.findById(p.getCategoryId()).orElse(null);
        return new ProductView(p, c, vs.stream().map(v -> new VariantView(v, byVariant.get(v.getId()))).toList(), imgs, attributes.findByCategoryIdOrderByNameAsc(p.getCategoryId()));
    }

    PageResult<ProductCard> cards(Query q, int page, int size, Sort sort) {
        long total = mongo.count(Query.of(q).limit(-1).skip(-1), Product.class);
        int s = Math.min(Math.max(size, 1), 60), pg = Math.max(page, 0);
        List<Product> ps = mongo.find(Query.of(q).with(PageRequest.of(pg, s, sort)), Product.class);
        Map<String, String> primary = images.findByProductIdIn(ps.stream().map(Product::getId).toList()).stream().filter(Image::isPrimary).collect(Collectors.toMap(Image::getProductId, Image::getId, (a, b) -> a));
        List<ProductCard> items = ps.stream().map(p -> new ProductCard(p.getId(), p.getTitle(), p.getBrand(), p.getCategoryId(), p.getMinPrice(), primary.get(p.getId()), p.getRatingAvg(), p.getRatingCount(), p.getSellerId(), p.getStatus(), p.getCreatedAt())).toList();
        return new PageResult<>(items, pg, s, total, (int) Math.ceil(total / (double) s));
    }

    public static Sort sortOf(String sort) {
        return switch (sort == null ? "" : sort) {
            case "price_asc" -> Sort.by(Sort.Order.asc("minPrice"), Sort.Order.desc("createdAt"));
            case "price_desc" -> Sort.by(Sort.Order.desc("minPrice"), Sort.Order.desc("createdAt"));
            case "rating" -> Sort.by(Sort.Order.desc("ratingAvg"), Sort.Order.desc("createdAt"));
            default -> Sort.by(Sort.Order.desc("createdAt"));
        };
    }

    // ---- public browsing --------------------------------------------------------------------------------------------------------
    public List<Category> activeCategories() { return categories.findByStatusOrderByNameAsc("ACTIVE"); }

    /** A category and all its descendants (so browsing "Electronics" includes "Mobiles"). */
    Set<String> withDescendants(String categoryId) {
        Set<String> out = new LinkedHashSet<>(); Deque<String> todo = new ArrayDeque<>(List.of(categoryId)); List<Category> all = categories.findAll();
        while (!todo.isEmpty()) { String c = todo.pop(); if (out.add(c)) all.stream().filter(x -> c.equals(x.getParentId())).forEach(x -> todo.push(x.getId())); }
        return out;
    }

    public PageResult<ProductCard> browse(String q, String categoryId, BigDecimal min, BigDecimal max, String brand, String sort, int page, int size) {
        List<Criteria> cs = new ArrayList<>(List.of(Criteria.where("status").is("PUBLISHED")));
        if (categoryId != null && !categoryId.isBlank()) cs.add(Criteria.where("categoryId").in(withDescendants(categoryId)));
        if (q != null && !q.isBlank()) { Pattern pat = Pattern.compile(Pattern.quote(q.trim()), Pattern.CASE_INSENSITIVE); cs.add(new Criteria().orOperator(Criteria.where("title").regex(pat), Criteria.where("brand").regex(pat), Criteria.where("description").regex(pat))); }
        if (brand != null && !brand.isBlank()) cs.add(Criteria.where("brand").regex(Pattern.compile("^" + Pattern.quote(brand.trim()) + "$", Pattern.CASE_INSENSITIVE)));
        if (min != null) cs.add(Criteria.where("minPrice").gte(min));
        if (max != null) cs.add(Criteria.where("minPrice").lte(max));
        return cards(new Query(new Criteria().andOperator(cs)), page, size, sortOf(sort));
    }

    public List<String> brands() {
        return mongo.findDistinct(new Query(Criteria.where("status").is("PUBLISHED")), "brand", Product.class, String.class).stream().filter(Objects::nonNull).sorted().toList();
    }

    public ProductView publicDetail(String id) {
        Product p = products.findById(id).filter(x -> "PUBLISHED".equals(x.getStatus())).orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "Product not found"));
        ProductView v = view(p);
        return new ProductView(strip(p), v.category(), v.variants().stream().map(x -> new VariantView(x.variant(), x.offer())).toList(), v.images(), v.attributeDefinitions());
    }

    /** Public view hides internal moderation notes and history. */
    Product strip(Product p) { Product c = new Product(); c.setId(p.getId()); c.setSellerId(p.getSellerId()); c.setCategoryId(p.getCategoryId()); c.setTitle(p.getTitle()); c.setDescription(p.getDescription()); c.setStatus(p.getStatus());
        c.setCreatedAt(p.getCreatedAt()); c.setBrand(p.getBrand()); c.setSpecifications(p.getSpecifications()); c.setSeo(p.getSeo()); c.setAttributes(p.getAttributes()); c.setMinPrice(p.getMinPrice()); c.setRatingAvg(p.getRatingAvg()); c.setRatingCount(p.getRatingCount()); return c; }

    public ImageFile publicImage(String productId, String imageId) {
        products.findById(productId).filter(x -> "PUBLISHED".equals(x.getStatus())).orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Image not found"));
        return file(productId, imageId);
    }

    public record ImageFile(byte[] bytes, String contentType) {}

    ImageFile file(String productId, String imageId) {
        Image i = images.findById(imageId).filter(x -> x.getProductId().equals(productId)).orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Image not found"));
        return new ImageFile(storage.get(i.getObjectKey()), i.getContentType());
    }

    // ---- categories and attributes (admin) ------------------------------------------------------------------------------------------
    public static String slugify(String s) { return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("[^\\p{ASCII}]", "").toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", ""); }

    public Category createCategory(AuthUser u, String name, String parentId) {
        down.require(u.userId(), u.userType(), "MANAGE_CATEGORIES", Map.of());
        if (parentId != null && !parentId.isBlank() && !categories.existsById(parentId)) throw ApiException.badRequest("PARENT_NOT_FOUND", "Parent category not found");
        Category c = new Category(); c.setId(Docs_id()); c.setName(name.trim()); c.setSlug(slugify(name)); c.setParentId(parentId == null || parentId.isBlank() ? null : parentId); c.setCreatedAt(Instant.now()); c.setUpdatedAt(c.getCreatedAt());
        try { return categories.save(c); } catch (DuplicateKeyException e) { throw ApiException.conflict("CATEGORY_EXISTS", "A category with this name already exists"); }
    }

    static String Docs_id() { return UUID.randomUUID().toString(); }

    public Category updateCategory(AuthUser u, String id, String name, String status) {
        down.require(u.userId(), u.userType(), "MANAGE_CATEGORIES", Map.of());
        Category c = categories.findById(id).orElseThrow(() -> ApiException.notFound("CATEGORY_NOT_FOUND", "Category not found"));
        if ("INACTIVE".equals(status) && "ACTIVE".equals(c.getStatus())) {
            if (products.countByCategoryId(id) > 0) throw ApiException.conflict("CATEGORY_IN_USE", "Products still use this category");
            if (categories.findAll().stream().anyMatch(x -> id.equals(x.getParentId()) && "ACTIVE".equals(x.getStatus()))) throw ApiException.conflict("CATEGORY_HAS_CHILDREN", "Deactivate its subcategories first");
        }
        c.setName(name.trim()); c.setSlug(slugify(name)); c.setStatus(status); c.setUpdatedAt(Instant.now());
        try { return categories.save(c); } catch (DuplicateKeyException e) { throw ApiException.conflict("CATEGORY_EXISTS", "A category with this name already exists"); }
    }

    public List<Category> adminCategories() { return categories.findAll(Sort.by("name")); }

    public List<Attribute> attributesOf(String categoryId) {
        // attributes are inherited from ancestors
        List<String> chain = new ArrayList<>(); String cur = categoryId; Set<String> seen = new HashSet<>();
        while (cur != null && seen.add(cur)) { chain.add(cur); String c = cur; cur = categories.findById(c).map(Category::getParentId).orElse(null); }
        return attributes.findByCategoryIdIn(chain);
    }

    public Attribute createAttribute(AuthUser u, String categoryId, String name, String valueType, List<String> options, boolean required, boolean filterable) {
        down.require(u.userId(), u.userType(), "MANAGE_CATEGORIES", Map.of());
        if (!categories.existsById(categoryId)) throw ApiException.badRequest("CATEGORY_NOT_FOUND", "Category not found");
        if ("ENUM".equals(valueType) && (options == null || options.size() < 2)) throw ApiException.badRequest("OPTIONS_REQUIRED", "Enumerated attributes need at least two options");
        Attribute a = new Attribute(); a.setId(Docs_id()); a.setCategoryId(categoryId); a.setName(name.trim()); a.setValueType(valueType); a.setOptions("ENUM".equals(valueType) ? options : new ArrayList<>());
        a.setRequired(required); a.setFilterable(filterable); a.setCreatedAt(Instant.now());
        try { return attributes.save(a); } catch (DuplicateKeyException e) { throw ApiException.conflict("ATTRIBUTE_EXISTS", "This category already has an attribute with that name"); }
    }

    public void deleteAttribute(AuthUser u, String id) {
        down.require(u.userId(), u.userType(), "MANAGE_CATEGORIES", Map.of());
        if (!attributes.existsById(id)) throw ApiException.notFound("ATTRIBUTE_NOT_FOUND", "Attribute not found");
        attributes.deleteById(id);
    }

    // ---- seller side ---------------------------------------------------------------------------------------------------------------
    Downstream.SellerInfo seller(AuthUser u) {
        down.require(u.userId(), u.userType(), "MANAGE_OWN_PRODUCTS", Map.of());
        Downstream.SellerInfo s = down.sellerOf(u.userId());
        return s;
    }

    Downstream.SellerInfo approvedSeller(AuthUser u) {
        Downstream.SellerInfo s = seller(u);
        if (!"APPROVED".equals(s.status())) throw ApiException.forbidden("SELLER_NOT_APPROVED", "Your seller account must be approved before you can manage products");
        return s;
    }

    Product ownProduct(AuthUser u, String id) {
        Downstream.SellerInfo s = seller(u);
        return products.findById(id).filter(p -> p.getSellerId().equals(s.sellerId().toString())).orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "Product not found"));
    }

    Product editable(AuthUser u, String id) {
        Product p = ownProduct(u, id);
        if (!EDITABLE.contains(p.getStatus())) throw ApiException.conflict("NOT_EDITABLE", "A product can only be edited while it is a draft or changes were requested (status: " + p.getStatus() + ")");
        return p;
    }

    public record ProductInput(String title, String description, String categoryId, String brand, List<Spec> specifications, Map<String, String> attributes, String metaTitle, String metaDescription) {}

    void checkInput(ProductInput in) {
        Category c = categories.findById(in.categoryId()).filter(x -> "ACTIVE".equals(x.getStatus())).orElseThrow(() -> ApiException.badRequest("CATEGORY_INVALID", "Choose an active category"));
        Map<String, Attribute> defs = attributesOf(c.getId()).stream().collect(Collectors.toMap(Attribute::getName, a -> a, (a, b) -> a));
        if (in.attributes() != null) for (var e : in.attributes().entrySet()) {
            Attribute d = defs.get(e.getKey());
            if (d == null) throw ApiException.badRequest("UNKNOWN_ATTRIBUTE", "'" + e.getKey() + "' is not an attribute of this category");
            if ("ENUM".equals(d.getValueType()) && !d.getOptions().contains(e.getValue())) throw ApiException.badRequest("INVALID_ATTRIBUTE_VALUE", "'" + e.getValue() + "' is not allowed for " + e.getKey());
            if ("NUMBER".equals(d.getValueType())) { try { new BigDecimal(e.getValue()); } catch (NumberFormatException ex) { throw ApiException.badRequest("INVALID_ATTRIBUTE_VALUE", e.getKey() + " must be a number"); } }
        }
    }

    void apply(Product p, ProductInput in) {
        p.setTitle(in.title().trim()); p.setDescription(in.description() == null ? "" : in.description().trim()); p.setCategoryId(in.categoryId()); p.setBrand(in.brand() == null || in.brand().isBlank() ? null : in.brand().trim());
        p.setSpecifications(in.specifications() == null ? new ArrayList<>() : new ArrayList<>(in.specifications())); p.setAttributes(in.attributes() == null ? new LinkedHashMap<>() : new LinkedHashMap<>(in.attributes()));
        p.setSeo(new Seo(p.getSeo() != null ? p.getSeo().slug() : slugify(in.title()) + "-" + p.getId().substring(0, 6), in.metaTitle(), in.metaDescription()));
        p.setUpdatedAt(Instant.now());
    }

    public Product create(AuthUser u, ProductInput in) {
        Downstream.SellerInfo s = approvedSeller(u); checkInput(in);
        Product p = new Product(); p.setId(Docs_id()); p.setSellerId(s.sellerId().toString()); p.setCreatedAt(Instant.now()); apply(p, in);
        p.getHistory().add(new HistoryEntry(null, "DRAFT", "Product created", u.userId().toString(), Instant.now()));
        return products.save(p);
    }

    public Product update(AuthUser u, String id, ProductInput in) {
        Product p = editable(u, id); checkInput(in); apply(p, in); return save(p);
    }

    Product save(Product p) {
        try { return products.save(p); } catch (org.springframework.dao.OptimisticLockingFailureException e) { throw ApiException.conflict("STALE_VERSION", "The product was changed elsewhere; reload and try again"); }
    }

    public PageResult<ProductCard> ownList(AuthUser u, String status, String q, int page, int size) {
        Downstream.SellerInfo s = seller(u);
        List<Criteria> cs = new ArrayList<>(List.of(Criteria.where("sellerId").is(s.sellerId().toString())));
        if (status != null && !status.isBlank()) cs.add(Criteria.where("status").is(status));
        if (q != null && !q.isBlank()) cs.add(Criteria.where("title").regex(Pattern.compile(Pattern.quote(q.trim()), Pattern.CASE_INSENSITIVE)));
        return cards(new Query(new Criteria().andOperator(cs)), page, size, Sort.by(Sort.Order.desc("updatedAt")));
    }

    public Map<String, Long> ownStats(AuthUser u) {
        Downstream.SellerInfo s = seller(u); Map<String, Long> m = new LinkedHashMap<>();
        for (String st : List.of("DRAFT", "PENDING_APPROVAL", "CHANGES_REQUESTED", "APPROVED", "PUBLISHED", "REJECTED", "ARCHIVED"))
            m.put(st.toLowerCase(), mongo.count(new Query(Criteria.where("sellerId").is(s.sellerId().toString()).and("status").is(st)), Product.class));
        return m;
    }

    public ProductView ownView(AuthUser u, String id) { return view(ownProduct(u, id)); }

    public Variant addVariant(AuthUser u, String productId, String sku, Map<String, String> attrs) {
        editable(u, productId);
        String code = sku.trim().toUpperCase();
        Variant v = new Variant(); v.setId(Docs_id()); v.setProductId(productId); v.setSku(code); v.setAttributes(attrs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(attrs)); v.setCreatedAt(Instant.now());
        try { return variants.save(v); } catch (DuplicateKeyException e) { throw ApiException.conflict("SKU_EXISTS", "SKU " + code + " is already in use"); }
    }

    public Variant updateVariant(AuthUser u, String productId, String variantId, Map<String, String> attrs, String status) {
        editable(u, productId);
        Variant v = variants.findById(variantId).filter(x -> x.getProductId().equals(productId)).orElseThrow(() -> ApiException.notFound("VARIANT_NOT_FOUND", "Variant not found"));
        v.setAttributes(attrs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(attrs)); if (status != null) v.setStatus(status);
        return variants.save(v);
    }

    public void deleteVariant(AuthUser u, String productId, String variantId) {
        editable(u, productId);
        Variant v = variants.findById(variantId).filter(x -> x.getProductId().equals(productId)).orElseThrow(() -> ApiException.notFound("VARIANT_NOT_FOUND", "Variant not found"));
        offers.findByVariantId(variantId).ifPresent(offers::delete); variants.delete(v); recomputeMin(productId);
    }

    /** Price changes never need re-approval, so they are allowed on any product that is not archived. */
    public Offer setPrice(AuthUser u, String productId, String variantId, BigDecimal price) {
        Product p = ownProduct(u, productId);
        if ("ARCHIVED".equals(p.getStatus())) throw ApiException.conflict("ARCHIVED", "Archived products cannot be priced");
        if (price == null || price.signum() <= 0 || price.scale() > 2 || price.compareTo(new BigDecimal("10000000")) > 0) throw ApiException.badRequest("INVALID_PRICE", "Price must be greater than 0, with at most 2 decimals");
        Variant v = variants.findById(variantId).filter(x -> x.getProductId().equals(productId)).orElseThrow(() -> ApiException.notFound("VARIANT_NOT_FOUND", "Variant not found"));
        Offer o = offers.findByVariantId(v.getId()).orElseGet(() -> { Offer n = new Offer(); n.setId(Docs_id()); n.setVariantId(v.getId()); n.setProductId(productId); n.setSellerId(p.getSellerId()); n.setCreatedAt(Instant.now()); return n; });
        java.math.BigDecimal old = o.getPrice(); boolean changed = old == null || old.compareTo(price) != 0;
        o.setPrice(price); o.setUpdatedAt(Instant.now()); offers.save(o); recomputeMin(productId);
        if (changed) { down.recordPriceChange(v.getSku(), p.getSellerId(), old, price, u.userId()); events.publish("ProductPriceChanged", productId, Map.of("productId", productId, "sellerId", p.getSellerId(), "status", p.getStatus())); }
        return o;
    }

    void recomputeMin(String productId) {
        Set<String> active = variants.findByProductId(productId).stream().filter(v -> "ACTIVE".equals(v.getStatus())).map(Variant::getId).collect(Collectors.toSet());
        BigDecimal min = offers.findByProductId(productId).stream().filter(o -> active.contains(o.getVariantId()) && "ACTIVE".equals(o.getStatus())).map(Offer::getPrice).min(Comparator.naturalOrder()).orElse(null);
        products.findById(productId).ifPresent(p -> { p.setMinPrice(min); p.setUpdatedAt(Instant.now()); products.save(p); });
    }

    public ImageView addImage(AuthUser u, String productId, byte[] data) {
        editable(u, productId);
        if (data.length == 0) throw ApiException.badRequest("EMPTY_FILE", "The file is empty");
        if (data.length > ImageStorage.MAX_BYTES) throw ApiException.badRequest("FILE_TOO_LARGE", "Images can be at most 5 MB");
        if (images.findByProductIdOrderBySortOrderAsc(productId).size() >= 8) throw ApiException.conflict("TOO_MANY_IMAGES", "A product can have at most 8 images");
        String key = "products/" + productId + "/" + UUID.randomUUID();
        String type = storage.put(key, data);
        Image i = new Image(); i.setId(Docs_id()); i.setProductId(productId); i.setObjectKey(key); i.setContentType(type); i.setCreatedAt(Instant.now());
        List<Image> existing = images.findByProductIdOrderBySortOrderAsc(productId);
        i.setSortOrder(existing.size()); i.setPrimary(existing.isEmpty());
        images.save(i);
        return new ImageView(i.getId(), i.isPrimary(), i.getSortOrder());
    }

    public void deleteImage(AuthUser u, String productId, String imageId) {
        editable(u, productId);
        Image i = images.findById(imageId).filter(x -> x.getProductId().equals(productId)).orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Image not found"));
        images.delete(i); storage.delete(i.getObjectKey());
        if (i.isPrimary()) images.findByProductIdOrderBySortOrderAsc(productId).stream().findFirst().ifPresent(n -> { n.setPrimary(true); images.save(n); });
    }

    public void setPrimaryImage(AuthUser u, String productId, String imageId) {
        editable(u, productId);
        List<Image> all = images.findByProductIdOrderBySortOrderAsc(productId);
        if (all.stream().noneMatch(x -> x.getId().equals(imageId))) throw ApiException.notFound("IMAGE_NOT_FOUND", "Image not found");
        all.forEach(x -> x.setPrimary(x.getId().equals(imageId))); images.saveAll(all);
    }

    public ImageFile ownImage(AuthUser u, String productId, String imageId) { ownProduct(u, productId); return file(productId, imageId); }

    /** What is still missing before a product can be sent for approval. */
    public List<String> missingForSubmit(Product p) {
        List<String> m = new ArrayList<>();
        if (p.getDescription() == null || p.getDescription().trim().length() < 20) m.add("a description of at least 20 characters");
        List<Variant> vs = variants.findByProductId(p.getId()).stream().filter(v -> "ACTIVE".equals(v.getStatus())).toList();
        if (vs.isEmpty()) m.add("at least one variant");
        Map<String, Offer> byVariant = offers.findByProductId(p.getId()).stream().collect(Collectors.toMap(Offer::getVariantId, o -> o, (a, b) -> a));
        if (vs.stream().anyMatch(v -> !byVariant.containsKey(v.getId()))) m.add("a price for every variant");
        if (images.findByProductIdOrderBySortOrderAsc(p.getId()).isEmpty()) m.add("at least one image");
        for (Attribute a : attributesOf(p.getCategoryId())) if (a.isRequired() && (p.getAttributes().get(a.getName()) == null || p.getAttributes().get(a.getName()).isBlank())) m.add("attribute '" + a.getName() + "'");
        return m;
    }

    Product transition(Product p, String to, String reason, String by, Set<String> from) {
        if (!from.contains(p.getStatus())) throw ApiException.conflict("INVALID_TRANSITION", "Cannot move a product from " + p.getStatus() + " to " + to);
        String fromStatus = p.getStatus();
        p.getHistory().add(new HistoryEntry(fromStatus, to, reason, by, Instant.now())); p.setStatus(to); p.setUpdatedAt(Instant.now());
        Product saved = save(p);
        String type = "PUBLISHED".equals(fromStatus) && "APPROVED".equals(to) ? "ProductUnpublished" : switch (to) { case "PENDING_APPROVAL" -> "ProductSubmitted"; case "APPROVED" -> "ProductApproved"; case "REJECTED" -> "ProductRejected"; case "CHANGES_REQUESTED" -> "ProductChangesRequested"; case "PUBLISHED" -> "ProductPublished"; default -> "ProductArchived"; };
        events.publish(type, saved.getId(), Map.of("productId", saved.getId(), "title", saved.getTitle(), "sellerId", saved.getSellerId(), "status", to, "reason", reason == null ? "" : reason));
        return saved;
    }

    public Product submit(AuthUser u, String id) {
        approvedSeller(u);
        Product p = editable(u, id);
        List<String> missing = missingForSubmit(p);
        if (!missing.isEmpty()) throw ApiException.conflict("PRODUCT_INCOMPLETE", "Still needed: " + String.join(", ", missing));
        p.setModerationRemarks(null);
        return transition(p, "PENDING_APPROVAL", "Submitted for approval", u.userId().toString(), Set.of("DRAFT", "CHANGES_REQUESTED"));
    }

    public Product publish(AuthUser u, String id) { approvedSeller(u); return transition(ownProduct(u, id), "PUBLISHED", "Published by seller", u.userId().toString(), Set.of("APPROVED")); }
    public Product unpublish(AuthUser u, String id) { return transition(ownProduct(u, id), "APPROVED", "Unpublished by seller", u.userId().toString(), Set.of("PUBLISHED")); }
    public Product archive(AuthUser u, String id) { return transition(ownProduct(u, id), "ARCHIVED", "Archived by seller", u.userId().toString(), Set.of("DRAFT", "CHANGES_REQUESTED", "APPROVED", "PUBLISHED", "REJECTED")); }

    // ---- admin side ----------------------------------------------------------------------------------------------------------------
    public PageResult<ProductCard> adminList(String status, String q, String sellerId, int page, int size) {
        List<Criteria> cs = new ArrayList<>();
        if (status != null && !status.isBlank()) cs.add(Criteria.where("status").is(status));
        cs.add(new Criteria().orOperator(Criteria.where("status").ne("DRAFT"), Criteria.where("history.reason").is(STAFF_CREATED))); // a seller's own drafts stay private
        if (sellerId != null && !sellerId.isBlank()) cs.add(Criteria.where("sellerId").is(sellerId));
        if (q != null && !q.isBlank()) cs.add(Criteria.where("title").regex(Pattern.compile(Pattern.quote(q.trim()), Pattern.CASE_INSENSITIVE)));
        return cards(new Query(new Criteria().andOperator(cs)), page, size, Sort.by(Sort.Order.desc("updatedAt")));
    }

    public Map<String, Long> adminStats() {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String st : List.of("PENDING_APPROVAL", "CHANGES_REQUESTED", "APPROVED", "PUBLISHED", "REJECTED", "ARCHIVED")) m.put(st.toLowerCase(), products.countByStatus(st));
        return m;
    }

    public ProductView adminView(String id) {
        return view(visibleToStaff(id));
    }

    public ImageFile adminImage(String productId, String imageId) {
        products.findById(productId).filter(x -> !"DRAFT".equals(x.getStatus())).orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Image not found"));
        return file(productId, imageId);
    }

    /** Administrators classify a product for tax; the class must have an active rate. */
    public Product setTaxClass(AuthUser u, String id, String taxClass) {
        down.require(u.userId(), u.userType(), "MODERATE_PRODUCTS", Map.of());
        String cls = taxClass.trim().toUpperCase();
        if (!down.taxClasses().contains(cls)) throw ApiException.badRequest("TAX_CLASS_UNKNOWN", "No active tax rate exists for class " + cls);
        Product p = products.findById(id).orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "Product not found"));
        p.setTaxClass(cls); return products.save(p);
    }

    public Product decide(AuthUser admin, String id, String decision, String remarks) {
        down.require(admin.userId(), admin.userType(), "MODERATE_PRODUCTS", Map.of("target.sellerId", products.findById(id).map(Product::getSellerId).orElse("")));
        Product p = products.findById(id).orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "Product not found"));
        if (!"PENDING_APPROVAL".equals(p.getStatus())) throw ApiException.conflict("NOT_PENDING", "Only products awaiting approval can be decided");
        if (!"APPROVED".equals(decision) && (remarks == null || remarks.trim().length() < 3)) throw ApiException.badRequest("REMARKS_REQUIRED", "Remarks are required to reject or request changes");
        String to = switch (decision) { case "APPROVED" -> "APPROVED"; case "REJECTED" -> "REJECTED"; case "CHANGES_REQUESTED" -> "CHANGES_REQUESTED"; default -> throw ApiException.badRequest("INVALID_DECISION", "Unknown decision"); };
        down.recordModeration(p.getId(), p.getSellerId(), admin.userId(), "REJECTED".equals(to) ? "REJECTED" : "APPROVED".equals(to) ? "APPROVED" : "PENDING", remarks);
        p.setModerationRemarks("APPROVED".equals(to) ? null : remarks.trim());
        return transition(p, to, "APPROVED".equals(to) ? "Approved by moderator" + (remarks == null || remarks.isBlank() ? "" : ": " + remarks.trim()) : remarks.trim(), admin.userId().toString(), Set.of("PENDING_APPROVAL"));
    }

    /** Admin takedown / restore of a live product. */
    public Product setLive(AuthUser admin, String id, boolean live, String reason) {
        down.require(admin.userId(), admin.userType(), "MODERATE_PRODUCTS", Map.of());
        Product p = products.findById(id).orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "Product not found"));
        if (reason == null || reason.trim().length() < 3) throw ApiException.badRequest("REASON_REQUIRED", "A reason is required");
        return live ? transition(p, "PUBLISHED", reason.trim(), admin.userId().toString(), Set.of("APPROVED")) : transition(p, "APPROVED", "Taken down: " + reason.trim(), admin.userId().toString(), Set.of("PUBLISHED"));
    }

    // ---- staff product management: one permission per action ------------------------------------------------------------------------
    static final String STAFF_CREATED = "Product created by staff";

    public void requireProductView(AuthUser u) { down.requireAny(u.userId(), u.userType(), "MODERATE_PRODUCTS", "PRODUCT_VIEW"); }

    private Product visibleToStaff(String id) {
        return products.findById(id)
                .filter(x -> !"DRAFT".equals(x.getStatus()) || x.getHistory().stream().anyMatch(h -> STAFF_CREATED.equals(h.reason())))
                .orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "Product not found"));
    }

    /** Creates a DRAFT on behalf of an approved seller, who then adds variants and images and submits it as usual. */
    public Product staffCreate(AuthUser u, UUID sellerId, ProductInput in) {
        down.require(u.userId(), u.userType(), "PRODUCT_CREATE", Map.of());
        Downstream.SellerInfo s = down.sellerById(sellerId);
        if (!"APPROVED".equals(s.status())) throw ApiException.conflict("SELLER_NOT_APPROVED", "Products can only be created for an approved seller");
        checkInput(in);
        Product p = new Product(); p.setId(Docs_id()); p.setSellerId(s.sellerId().toString()); p.setCreatedAt(Instant.now()); apply(p, in);
        p.getHistory().add(new HistoryEntry(null, "DRAFT", STAFF_CREATED, u.userId().toString(), Instant.now()));
        return products.save(p);
    }

    /** Same rule as for sellers: only a draft (or one returned for changes) can be edited, so moderation cannot be bypassed. */
    public Product staffUpdate(AuthUser u, String id, ProductInput in) {
        down.require(u.userId(), u.userType(), "PRODUCT_UPDATE", Map.of());
        Product p = visibleToStaff(id);
        if (!EDITABLE.contains(p.getStatus())) throw ApiException.conflict("NOT_EDITABLE", "A product can only be edited while it is a draft or changes were requested (status: " + p.getStatus() + ")");
        checkInput(in); apply(p, in); return save(p);
    }

    /** "Delete" is the platform's soft removal: the product is archived, never physically removed. */
    public Product staffArchive(AuthUser u, String id) {
        down.require(u.userId(), u.userType(), "PRODUCT_DELETE", Map.of());
        return transition(visibleToStaff(id), "ARCHIVED", "Archived by staff", u.userId().toString(), Set.of("DRAFT", "CHANGES_REQUESTED", "APPROVED", "PUBLISHED", "REJECTED"));
    }

    public record SellerOption(UUID sellerId, String sellerCode, String businessName) {}

    /** The approved sellers a product can be created for (no other seller data is exposed). */
    public List<SellerOption> staffSellers(AuthUser u) {
        down.require(u.userId(), u.userType(), "PRODUCT_CREATE", Map.of());
        return down.approvedSellers().stream().map(s -> new SellerOption(s.sellerId(), s.sellerCode(), s.businessName())).toList();
    }

    private static final int EXPORT_LIMIT = 5000;

    public String staffExport(AuthUser u) {
        down.require(u.userId(), u.userType(), "PRODUCT_EXPORT", Map.of());
        Query query = new Query(new Criteria().orOperator(Criteria.where("status").ne("DRAFT"), Criteria.where("history.reason").is(STAFF_CREATED)))
                .with(Sort.by(Sort.Order.desc("updatedAt"))).limit(EXPORT_LIMIT);
        StringBuilder csv = new StringBuilder("id,sellerId,title,brand,categoryId,status,updatedAt\r\n");
        for (Product p : mongo.find(query, Product.class))
            csv.append(String.join(",", cell(p.getId()), cell(p.getSellerId()), cell(p.getTitle()), cell(p.getBrand()), cell(p.getCategoryId()), cell(p.getStatus()), cell(p.getUpdatedAt()))).append("\r\n");
        return csv.toString();
    }

    /** Quotes every cell and neutralises spreadsheet formulas in seller-supplied text. */
    static String cell(Object value) {
        String v = value == null ? "" : String.valueOf(value);
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }
}
