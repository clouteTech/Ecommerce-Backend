package com.shop.support.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;

/**
 * Storefront content: pages (about, help, policies), banners and promotional campaigns. Each item is DRAFT until published; guests only ever see
 * PUBLISHED items inside their date window. Every create, edit and publish step is kept in content_publication_history.
 */
@Service
public class ContentService {
    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final InternalClient authz;
    public ContentService(JdbcTemplate jdbc, TransactionTemplate tx, @Qualifier("authzClient") InternalClient authz) { this.jdbc = jdbc; this.tx = tx; this.authz = authz; }

    record Decision(boolean allowed, String reason, String policy) {}
    public record Page(UUID id, String slug, String title, String body, String status, Instant publishedAt, Instant updatedAt) {}
    public record Banner(UUID id, String title, String subtitle, String imageUrl, String linkUrl, String placement, String status, Instant startsAt, Instant endsAt, int sortOrder, Instant updatedAt) {}
    public record Campaign(UUID id, String name, String description, String status, Instant startsAt, Instant endsAt, List<String> productIds, Instant updatedAt) {}
    public record Event(String action, String actor, String note, Instant createdAt) {}

    private void require(AuthUser u) {
        Decision d = authz.post("/api/internal/authz/check", Map.of("userId", u.userId(), "userType", u.userType(), "permission", "MODERATE_PRODUCTS", "context", Map.of()), Decision.class);
        if (d == null || !d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the MODERATE_PRODUCTS permission");
    }
    private void log(String type, UUID id, String action, AuthUser u, String note) { jdbc.update("insert into content_publication_history (entity_type, entity_id, action, actor, note) values (?,?,?,?,?)", type, id, action, u.userId().toString(), note); }
    private static Instant ts(java.sql.Timestamp t) { return t == null ? null : t.toInstant(); }
    private static java.sql.Timestamp sql(Instant i) { return i == null ? null : java.sql.Timestamp.from(i); }

    /** Links and images must stay on the site or use https, so a banner can never carry a script or a plain-http resource. */
    static String safeUrl(String v, String what) {
        if (v == null || v.isBlank()) return null; String s = v.trim();
        boolean ok = (s.startsWith("/") && !s.startsWith("//")) || s.startsWith("https://");
        if (!ok || s.chars().anyMatch(c -> c < 32 || c == '<' || c == '>' || c == '"' || c == '\'' || c == '\\')) throw ApiException.badRequest("URL_INVALID", what + " must be a path on this site (starting with /) or an https:// address");
        return s;
    }
    private static void window(Instant from, Instant to) { if (from != null && to != null && !to.isAfter(from)) throw ApiException.badRequest("WINDOW_INVALID", "The end must be after the start"); }

    // ---- pages ----
    private static final RowMapper<Page> PAGE = (r, i) -> new Page(r.getObject("id", UUID.class), r.getString("slug"), r.getString("title"), r.getString("body"), r.getString("status"), ts(r.getTimestamp("published_at")), ts(r.getTimestamp("updated_at")));
    public List<Page> publicPages() { return jdbc.query("select * from content_pages where status = 'PUBLISHED' order by title", PAGE).stream().map(p -> new Page(p.id(), p.slug(), p.title(), null, p.status(), p.publishedAt(), p.updatedAt())).toList(); }
    public Page publicPage(String slug) { return jdbc.query("select * from content_pages where slug = ? and status = 'PUBLISHED'", PAGE, slug).stream().findFirst().orElseThrow(() -> ApiException.notFound("PAGE_NOT_FOUND", "Page not found")); }
    public List<Page> pages(AuthUser u, String status) { require(u); return jdbc.query("select * from content_pages where (?::text is null or status = ?) order by updated_at desc", PAGE, blank(status), blank(status)); }
    public Page createPage(AuthUser u, String slug, String title, String body) {
        require(u); UUID id = UUID.randomUUID();
        try { tx.executeWithoutResult(s -> { jdbc.update("insert into content_pages (id, slug, title, body, created_by, updated_by) values (?,?,?,?,?,?)", id, slug, title.trim(), body, u.userId().toString(), u.userId().toString()); log("PAGE", id, "CREATED", u, null); }); }
        catch (DuplicateKeyException e) { throw ApiException.conflict("SLUG_EXISTS", "A page with this address already exists"); }
        return jdbc.queryForObject("select * from content_pages where id = ?", PAGE, id);
    }
    public Page updatePage(AuthUser u, UUID id, String title, String body) {
        require(u); getPage(id);
        tx.executeWithoutResult(s -> { jdbc.update("update content_pages set title = ?, body = ?, updated_by = ?, updated_at = now() where id = ?", title.trim(), body, u.userId().toString(), id); log("PAGE", id, "UPDATED", u, null); });
        return getPage(id);
    }
    public Page setPageStatus(AuthUser u, UUID id, String status) {
        require(u); Page p = getPage(id); if (p.status().equals(status)) return p;
        tx.executeWithoutResult(s -> { jdbc.update("update content_pages set status = ?, published_at = case when ? = 'PUBLISHED' then now() else published_at end, updated_by = ?, updated_at = now() where id = ?", status, status, u.userId().toString(), id); log("PAGE", id, action(p.status(), status), u, null); });
        return getPage(id);
    }
    private Page getPage(UUID id) { return jdbc.query("select * from content_pages where id = ?", PAGE, id).stream().findFirst().orElseThrow(() -> ApiException.notFound("PAGE_NOT_FOUND", "Page not found")); }

    // ---- banners ----
    private static final RowMapper<Banner> BANNER = (r, i) -> new Banner(r.getObject("id", UUID.class), r.getString("title"), r.getString("subtitle"), r.getString("image_url"), r.getString("link_url"), r.getString("placement"), r.getString("status"), ts(r.getTimestamp("starts_at")), ts(r.getTimestamp("ends_at")), r.getInt("sort_order"), ts(r.getTimestamp("updated_at")));
    public List<Banner> liveBanners(String placement) { return jdbc.query("select * from banners where status = 'PUBLISHED' and (starts_at is null or starts_at <= now()) and (ends_at is null or ends_at > now()) and (?::text is null or placement = ?) order by sort_order, created_at desc", BANNER, blank(placement), blank(placement)); }
    public List<Banner> banners(AuthUser u, String status) { require(u); return jdbc.query("select * from banners where (?::text is null or status = ?) order by placement, sort_order, created_at desc", BANNER, blank(status), blank(status)); }
    public Banner createBanner(AuthUser u, String title, String subtitle, String image, String link, String placement, Instant from, Instant to, int sort) {
        require(u); window(from, to); UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> { jdbc.update("insert into banners (id, title, subtitle, image_url, link_url, placement, starts_at, ends_at, sort_order, updated_by) values (?,?,?,?,?,?,?,?,?,?)", id, title.trim(), subtitle, safeUrl(image, "The image address"), safeUrl(link, "The link"), placement, sql(from), sql(to), sort, u.userId().toString()); log("BANNER", id, "CREATED", u, null); });
        return getBanner(id);
    }
    public Banner updateBanner(AuthUser u, UUID id, String title, String subtitle, String image, String link, String placement, Instant from, Instant to, int sort) {
        require(u); window(from, to); getBanner(id);
        tx.executeWithoutResult(s -> { jdbc.update("update banners set title = ?, subtitle = ?, image_url = ?, link_url = ?, placement = ?, starts_at = ?, ends_at = ?, sort_order = ?, updated_by = ?, updated_at = now() where id = ?", title.trim(), subtitle, safeUrl(image, "The image address"), safeUrl(link, "The link"), placement, sql(from), sql(to), sort, u.userId().toString(), id); log("BANNER", id, "UPDATED", u, null); });
        return getBanner(id);
    }
    public Banner setBannerStatus(AuthUser u, UUID id, String status) {
        require(u); Banner b = getBanner(id); if (b.status().equals(status)) return b;
        tx.executeWithoutResult(s -> { jdbc.update("update banners set status = ?, updated_by = ?, updated_at = now() where id = ?", status, u.userId().toString(), id); log("BANNER", id, action(b.status(), status), u, null); });
        return getBanner(id);
    }
    private Banner getBanner(UUID id) { return jdbc.query("select * from banners where id = ?", BANNER, id).stream().findFirst().orElseThrow(() -> ApiException.notFound("BANNER_NOT_FOUND", "Banner not found")); }

    // ---- campaigns ----
    private static final RowMapper<Campaign> CAMPAIGN = (r, i) -> new Campaign(r.getObject("id", UUID.class), r.getString("name"), r.getString("description"), r.getString("status"), ts(r.getTimestamp("starts_at")), ts(r.getTimestamp("ends_at")),
            r.getString("product_ids").isBlank() ? List.of() : Arrays.asList(r.getString("product_ids").split(",")), ts(r.getTimestamp("updated_at")));
    public List<Campaign> liveCampaigns() { return jdbc.query("select * from campaigns where status = 'PUBLISHED' and (starts_at is null or starts_at <= now()) and (ends_at is null or ends_at > now()) order by starts_at desc nulls last", CAMPAIGN); }
    public List<Campaign> campaigns(AuthUser u, String status) { require(u); return jdbc.query("select * from campaigns where (?::text is null or status = ?) order by updated_at desc", CAMPAIGN, blank(status), blank(status)); }
    private static String ids(List<String> productIds) {
        List<String> clean = new ArrayList<>(); for (String p : productIds == null ? List.<String>of() : productIds) { String x = p == null ? "" : p.trim(); if (!x.matches("^[A-Za-z0-9-]{8,60}$")) throw ApiException.badRequest("PRODUCT_ID_INVALID", "Product ids look like 00000000-0000-0000-0012-000000000004"); if (!clean.contains(x)) clean.add(x); }
        if (clean.size() > 24) throw ApiException.badRequest("TOO_MANY_PRODUCTS", "A campaign can feature at most 24 products"); return String.join(",", clean);
    }
    public Campaign createCampaign(AuthUser u, String name, String description, Instant from, Instant to, List<String> productIds) {
        require(u); window(from, to); UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> { jdbc.update("insert into campaigns (id, name, description, starts_at, ends_at, product_ids, updated_by) values (?,?,?,?,?,?,?)", id, name.trim(), description, sql(from), sql(to), ids(productIds), u.userId().toString()); log("CAMPAIGN", id, "CREATED", u, null); });
        return getCampaign(id);
    }
    public Campaign updateCampaign(AuthUser u, UUID id, String name, String description, Instant from, Instant to, List<String> productIds) {
        require(u); window(from, to); getCampaign(id);
        tx.executeWithoutResult(s -> { jdbc.update("update campaigns set name = ?, description = ?, starts_at = ?, ends_at = ?, product_ids = ?, updated_by = ?, updated_at = now() where id = ?", name.trim(), description, sql(from), sql(to), ids(productIds), u.userId().toString(), id); log("CAMPAIGN", id, "UPDATED", u, null); });
        return getCampaign(id);
    }
    public Campaign setCampaignStatus(AuthUser u, UUID id, String status) {
        require(u); Campaign c = getCampaign(id); if (c.status().equals(status)) return c;
        tx.executeWithoutResult(s -> { jdbc.update("update campaigns set status = ?, updated_by = ?, updated_at = now() where id = ?", status, u.userId().toString(), id); log("CAMPAIGN", id, action(c.status(), status), u, null); });
        return getCampaign(id);
    }
    private Campaign getCampaign(UUID id) { return jdbc.query("select * from campaigns where id = ?", CAMPAIGN, id).stream().findFirst().orElseThrow(() -> ApiException.notFound("CAMPAIGN_NOT_FOUND", "Campaign not found")); }

    public List<Event> history(AuthUser u, String type, UUID id) {
        require(u); return jdbc.query("select action, actor, note, created_at from content_publication_history where entity_type = ? and entity_id = ? order by created_at", (r, i) -> new Event(r.getString(1), r.getString(2), r.getString(3), r.getTimestamp(4).toInstant()), type.toUpperCase(), id);
    }
    private static String action(String from, String to) { return "PUBLISHED".equals(to) ? "PUBLISHED" : "ARCHIVED".equals(to) ? "ARCHIVED" : "UNPUBLISHED"; }
    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
