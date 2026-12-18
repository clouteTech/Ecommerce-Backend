package com.shop.catalog.api;

import com.shop.catalog.domain.Docs.*;
import com.shop.catalog.service.CatalogService;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@RestController
public class CatalogController {
    public record SpecBody(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 300) String value) {}
    public record ProductBody(@NotBlank @Size(min = 3, max = 200) String title, @Size(max = 5000) String description, @NotBlank String categoryId, @Size(max = 80) String brand,
                              @Size(max = 30) List<@Valid SpecBody> specifications, Map<String, @Size(max = 200) String> attributes,
                              @Size(max = 70) String metaTitle, @Size(max = 160) String metaDescription) {
        CatalogService.ProductInput toInput() {
            return new CatalogService.ProductInput(title, description, categoryId, brand, specifications == null ? null : specifications.stream().map(s -> new Spec(s.name().trim(), s.value().trim())).toList(), attributes, metaTitle, metaDescription);
        }
    }
    public record VariantBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9-]{3,40}$", message = "3-40 letters, digits or -") String sku, Map<String, @Size(max = 100) String> attributes) {}
    public record VariantUpdate(Map<String, @Size(max = 100) String> attributes, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}
    public record PriceBody(@NotNull @DecimalMin("0.01") @Digits(integer = 8, fraction = 2) BigDecimal price) {}
    public record DecisionBody(@NotBlank @Pattern(regexp = "APPROVED|REJECTED|CHANGES_REQUESTED") String decision, @Size(max = 300) String remarks) {}
    public record LiveBody(@NotNull Boolean live, @NotBlank @Size(min = 3, max = 300) String reason) {}
    public record CategoryBody(@NotBlank @Size(min = 2, max = 100) String name, String parentId) {}
    public record CategoryUpdate(@NotBlank @Size(min = 2, max = 100) String name, @NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}
    public record AttributeBody(@NotBlank String categoryId, @NotBlank @Size(max = 60) String name, @NotBlank @Pattern(regexp = "TEXT|NUMBER|ENUM") String valueType, List<@Size(max = 60) String> options, boolean required, boolean filterable) {}

    private final CatalogService svc;
    public CatalogController(CatalogService svc) { this.svc = svc; }

    static ResponseEntity<byte[]> image(CatalogService.ImageFile f, boolean cache) {
        var b = ResponseEntity.ok().contentType(MediaType.parseMediaType(f.contentType())).header("X-Content-Type-Options", "nosniff");
        return (cache ? b.cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic()) : b.cacheControl(CacheControl.noStore())).body(f.bytes());
    }

    // ---- public (guest and customers) ------------------------------------------------------------------------------------------------
    @GetMapping("/api/catalog/categories") public List<Category> categories() { return svc.activeCategories(); }
    @GetMapping("/api/catalog/categories/{id}/attributes") public List<Attribute> categoryAttributes(@PathVariable String id) { return svc.attributesOf(id); }
    @GetMapping("/api/catalog/brands") public List<String> brands() { return svc.brands(); }

    @GetMapping("/api/catalog/products")
    public CatalogService.PageResult<CatalogService.ProductCard> browse(@RequestParam(required = false) String q, @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) BigDecimal minPrice, @RequestParam(required = false) BigDecimal maxPrice, @RequestParam(required = false) String brand,
            @RequestParam(required = false) String sort, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "12") int size) {
        return svc.browse(q, categoryId, minPrice, maxPrice, brand, sort, page, size);
    }

    @GetMapping("/api/catalog/products/{id}") public CatalogService.ProductView detail(@PathVariable String id) { return svc.publicDetail(id); }
    @GetMapping("/api/catalog/products/{id}/images/{imageId}/file")
    public ResponseEntity<byte[]> publicImage(@PathVariable String id, @PathVariable String imageId) { return image(svc.publicImage(id, imageId), true); }

    // ---- seller ----------------------------------------------------------------------------------------------------------------------
    @GetMapping("/api/seller/products")
    public CatalogService.PageResult<CatalogService.ProductCard> ownList(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.ownList(u, status, q, page, size); }
    @GetMapping("/api/seller/products/stats") public Map<String, Long> ownStats(@AuthenticationPrincipal AuthUser u) { return svc.ownStats(u); }
    @PostMapping("/api/seller/products") @ResponseStatus(HttpStatus.CREATED)
    public Product create(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ProductBody b) { return svc.create(u, b.toInput()); }
    @GetMapping("/api/seller/products/{id}") public CatalogService.ProductView ownView(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.ownView(u, id); }
    @PutMapping("/api/seller/products/{id}") public Product update(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody ProductBody b) { return svc.update(u, id, b.toInput()); }
    @PostMapping("/api/seller/products/{id}/variants") @ResponseStatus(HttpStatus.CREATED)
    public Variant addVariant(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody VariantBody b) { return svc.addVariant(u, id, b.sku(), b.attributes()); }
    @PutMapping("/api/seller/products/{id}/variants/{vid}")
    public Variant updateVariant(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String vid, @Valid @RequestBody VariantUpdate b) { return svc.updateVariant(u, id, vid, b.attributes(), b.status()); }
    @DeleteMapping("/api/seller/products/{id}/variants/{vid}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteVariant(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String vid) { svc.deleteVariant(u, id, vid); }
    @PutMapping("/api/seller/products/{id}/variants/{vid}/price")
    public Offer price(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String vid, @Valid @RequestBody PriceBody b) { return svc.setPrice(u, id, vid, b.price()); }

    @PostMapping(value = "/api/seller/products/{id}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE) @ResponseStatus(HttpStatus.CREATED)
    public CatalogService.ImageView upload(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @RequestPart("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) throw ApiException.badRequest("EMPTY_FILE", "The file is empty");
        return svc.addImage(u, id, file.getBytes());
    }
    @DeleteMapping("/api/seller/products/{id}/images/{iid}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteImage(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String iid) { svc.deleteImage(u, id, iid); }
    @PutMapping("/api/seller/products/{id}/images/{iid}/primary") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void primary(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String iid) { svc.setPrimaryImage(u, id, iid); }
    @GetMapping("/api/seller/products/{id}/images/{iid}/file")
    public ResponseEntity<byte[]> ownImage(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String iid) { return image(svc.ownImage(u, id, iid), false); }

    @PostMapping("/api/seller/products/{id}/submit") public Product submit(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.submit(u, id); }
    @PostMapping("/api/seller/products/{id}/publish") public Product publish(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.publish(u, id); }
    @PostMapping("/api/seller/products/{id}/unpublish") public Product unpublish(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.unpublish(u, id); }
    @PostMapping("/api/seller/products/{id}/archive") public Product archive(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.archive(u, id); }

    // ---- admin / super admin ---------------------------------------------------------------------------------------------------------
    @GetMapping("/api/admin/products")
    public CatalogService.PageResult<CatalogService.ProductCard> adminList(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(required = false) String sellerId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { svc.requireProductView(u); return svc.adminList(status, q, sellerId, page, size); }
    @GetMapping("/api/admin/products/stats") public Map<String, Long> adminStats() { return svc.adminStats(); }
    @GetMapping("/api/admin/products/{id}") public CatalogService.ProductView adminView(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { svc.requireProductView(u); return svc.adminView(id); }
    // Staff product management (permission checks are in the service).
    public record StaffProductBody(@jakarta.validation.constraints.NotNull java.util.UUID sellerId, @jakarta.validation.constraints.NotNull @Valid ProductBody product) {}

    @PostMapping("/api/admin/products") @ResponseStatus(HttpStatus.CREATED)
    public Product staffCreate(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody StaffProductBody b) { return svc.staffCreate(u, b.sellerId(), b.product().toInput()); }
    @PutMapping("/api/admin/products/{id}")
    public Product staffUpdate(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody ProductBody b) { return svc.staffUpdate(u, id, b.toInput()); }
    @DeleteMapping("/api/admin/products/{id}")
    public Product staffArchive(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.staffArchive(u, id); }
    @GetMapping("/api/admin/products/sellers")
    public java.util.List<CatalogService.SellerOption> staffSellers(@AuthenticationPrincipal AuthUser u) { return svc.staffSellers(u); }
    @GetMapping("/api/admin/products/export")
    public ResponseEntity<byte[]> staffExport(@AuthenticationPrincipal AuthUser u) {
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=\"products.csv\"").header("Content-Type", "text/csv; charset=UTF-8")
                .body(svc.staffExport(u).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @GetMapping("/api/admin/products/{id}/images/{iid}/file")
    public ResponseEntity<byte[]> adminImage(@PathVariable String id, @PathVariable String iid) { return image(svc.adminImage(id, iid), false); }
    public record TaxClassBody(@NotBlank @Pattern(regexp = "^[A-Za-z][A-Za-z0-9_]{1,29}$") String taxClass) {}
    @PutMapping("/api/admin/products/{id}/tax-class")
    public Product setTaxClass(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody TaxClassBody b) { return svc.setTaxClass(u, id, b.taxClass()); }

    @PostMapping("/api/admin/products/{id}/decision")
    public Product decide(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody DecisionBody b) { return svc.decide(u, id, b.decision(), b.remarks()); }
    @PostMapping("/api/admin/products/{id}/live")
    public Product live(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody LiveBody b) { return svc.setLive(u, id, b.live(), b.reason()); }

    @GetMapping("/api/admin/categories") public List<Category> allCategories() { return svc.adminCategories(); }
    @PostMapping("/api/admin/categories") @ResponseStatus(HttpStatus.CREATED)
    public Category createCategory(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CategoryBody b) { return svc.createCategory(u, b.name(), b.parentId()); }
    @PutMapping("/api/admin/categories/{id}")
    public Category updateCategory(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody CategoryUpdate b) { return svc.updateCategory(u, id, b.name(), b.status()); }
    @PostMapping("/api/admin/attributes") @ResponseStatus(HttpStatus.CREATED)
    public Attribute createAttribute(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody AttributeBody b) { return svc.createAttribute(u, b.categoryId(), b.name(), b.valueType(), b.options(), b.required(), b.filterable()); }
    @DeleteMapping("/api/admin/attributes/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAttribute(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { svc.deleteAttribute(u, id); }
}
