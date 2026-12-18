package com.shop.support.api;

import com.shop.common.security.AuthUser;
import com.shop.support.service.ContentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController @org.springframework.validation.annotation.Validated
public class ContentController {
    public record PageBody(@NotBlank @Pattern(regexp = "^[a-z0-9][a-z0-9-]{1,59}$", message = "lower-case letters, digits and - only") String slug, @NotBlank @Size(min = 2, max = 120) String title, @NotBlank @Size(min = 10, max = 20000) String body) {}
    public record PageEdit(@NotBlank @Size(min = 2, max = 120) String title, @NotBlank @Size(min = 10, max = 20000) String body) {}
    public record BannerBody(@NotBlank @Size(min = 2, max = 100) String title, @Size(max = 200) String subtitle, @Size(max = 300) String imageUrl, @Size(max = 300) String linkUrl, @NotBlank @Pattern(regexp = "HOME_HERO|HOME_STRIP|SHOP_TOP") String placement, Instant startsAt, Instant endsAt, @Min(0) @Max(1000) int sortOrder) {}
    public record CampaignBody(@NotBlank @Size(min = 2, max = 100) String name, @Size(max = 1000) String description, Instant startsAt, Instant endsAt, @Size(max = 24) List<String> productIds) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "DRAFT|PUBLISHED|ARCHIVED") String status) {}

    private final ContentService svc;
    public ContentController(ContentService svc) { this.svc = svc; }
    private static <T> ResponseEntity<T> cached(T body) { return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.SECONDS).cachePublic()).body(body); }

    // public (guests): only published, in-window content
    @GetMapping("/api/content/pages") public ResponseEntity<List<ContentService.Page>> pages() { return cached(svc.publicPages()); }
    @GetMapping("/api/content/pages/{slug}") public ResponseEntity<ContentService.Page> page(@PathVariable String slug) { return cached(svc.publicPage(slug)); }
    @GetMapping("/api/content/banners") public ResponseEntity<List<ContentService.Banner>> banners(@RequestParam(required = false) String placement) { return cached(svc.liveBanners(placement)); }
    @GetMapping("/api/content/campaigns") public ResponseEntity<List<ContentService.Campaign>> campaigns() { return cached(svc.liveCampaigns()); }

    // management
    @GetMapping("/api/admin/content/pages") public List<ContentService.Page> adminPages(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status) { return svc.pages(u, status); }
    @PostMapping("/api/admin/content/pages") @ResponseStatus(HttpStatus.CREATED) public ContentService.Page createPage(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody PageBody b) { return svc.createPage(u, b.slug(), b.title(), b.body()); }
    @PutMapping("/api/admin/content/pages/{id}") public ContentService.Page editPage(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody PageEdit b) { return svc.updatePage(u, id, b.title(), b.body()); }
    @PutMapping("/api/admin/content/pages/{id}/status") public ContentService.Page pageStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setPageStatus(u, id, b.status()); }

    @GetMapping("/api/admin/content/banners") public List<ContentService.Banner> adminBanners(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status) { return svc.banners(u, status); }
    @PostMapping("/api/admin/content/banners") @ResponseStatus(HttpStatus.CREATED) public ContentService.Banner createBanner(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody BannerBody b) { return svc.createBanner(u, b.title(), b.subtitle(), b.imageUrl(), b.linkUrl(), b.placement(), b.startsAt(), b.endsAt(), b.sortOrder()); }
    @PutMapping("/api/admin/content/banners/{id}") public ContentService.Banner editBanner(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody BannerBody b) { return svc.updateBanner(u, id, b.title(), b.subtitle(), b.imageUrl(), b.linkUrl(), b.placement(), b.startsAt(), b.endsAt(), b.sortOrder()); }
    @PutMapping("/api/admin/content/banners/{id}/status") public ContentService.Banner bannerStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setBannerStatus(u, id, b.status()); }

    @GetMapping("/api/admin/content/campaigns") public List<ContentService.Campaign> adminCampaigns(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status) { return svc.campaigns(u, status); }
    @PostMapping("/api/admin/content/campaigns") @ResponseStatus(HttpStatus.CREATED) public ContentService.Campaign createCampaign(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CampaignBody b) { return svc.createCampaign(u, b.name(), b.description(), b.startsAt(), b.endsAt(), b.productIds()); }
    @PutMapping("/api/admin/content/campaigns/{id}") public ContentService.Campaign editCampaign(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody CampaignBody b) { return svc.updateCampaign(u, id, b.name(), b.description(), b.startsAt(), b.endsAt(), b.productIds()); }
    @PutMapping("/api/admin/content/campaigns/{id}/status") public ContentService.Campaign campaignStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setCampaignStatus(u, id, b.status()); }

    @GetMapping("/api/admin/content/{type}/{id}/history") public List<ContentService.Event> history(@AuthenticationPrincipal AuthUser u, @PathVariable @Pattern(regexp = "pages|banners|campaigns") String type, @PathVariable UUID id) {
        return svc.history(u, "pages".equals(type) ? "PAGE" : "banners".equals(type) ? "BANNER" : "CAMPAIGN", id);
    }
}
