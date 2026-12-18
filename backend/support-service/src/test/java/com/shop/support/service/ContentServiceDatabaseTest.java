package com.shop.support.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real PostgreSQL: pages, banners and campaigns stay hidden until published and inside their date window; links cannot carry scripts. */
@Testcontainers
class ContentServiceDatabaseTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static JdbcTemplate jdbc;
    static TransactionTemplate tx;

    InternalClient authz = mock(InternalClient.class);
    ContentService svc;
    final AuthUser editor = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        DriverManagerDataSource ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    @BeforeEach
    void setUp() {
        svc = new ContentService(jdbc, tx, authz);
        when(authz.post(anyString(), any(), eq(ContentService.Decision.class))).thenReturn(new ContentService.Decision(true, "ok", "p"));
    }

    private static String slug() { return "pg-" + UUID.randomUUID().toString().substring(0, 8); }
    private ApiException fails(Runnable r) { return assertThrows(ApiException.class, r::run); }
    private static final String BODY = "A body that is long enough.";

    // ---- safeUrl ----

    @ParameterizedTest
    @ValueSource(strings = {"/shop", "/shop?cat=1&x=2", "https://cdn.example.com/a.png", "  /trimmed  "})
    void siteRelativeAndHttpsLinksAreAccepted(String url) {
        assertEquals(url.trim(), ContentService.safeUrl(url, "The link"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://insecure.example.com", "javascript:alert(1)", "//evil.example.com/x", "data:text/html,<script>", "ftp://x/y", "relative/path", "/ok\"onmouseover=\"x", "/a<b", "/a>b", "/a'b", "/a\\b", "https://x/\u0007y"})
    void unsafeLinksAreRejected(String url) {
        ApiException e = fails(() -> ContentService.safeUrl(url, "The link"));
        assertEquals("URL_INVALID", e.code());
        assertEquals(HttpStatus.BAD_REQUEST, e.status());
    }

    @Test
    void aTrailingControlCharacterIsTrimmedAwayAndNeverStored() {
        assertEquals("https://x/", ContentService.safeUrl("https://x/\u0007", "The link"));
    }

    @Test
    void blankLinksMeanNoLink() {
        assertNull(ContentService.safeUrl(null, "x"));
        assertNull(ContentService.safeUrl("   ", "x"));
    }

    // ---- pages ----

    @Test
    void aNewPageIsADraftInvisibleToTheStorefront() {
        String s = slug();
        ContentService.Page p = svc.createPage(editor, s, "  Terms  ", BODY);
        assertEquals("DRAFT", p.status());
        assertEquals("Terms", p.title());
        assertNull(p.publishedAt());
        assertEquals("PAGE_NOT_FOUND", fails(() -> svc.publicPage(s)).code());
        assertTrue(svc.publicPages().stream().noneMatch(x -> x.slug().equals(s)));
        assertTrue(svc.pages(editor, "DRAFT").stream().anyMatch(x -> x.slug().equals(s)), "editors can see drafts");
    }

    @Test
    void publishingMakesAPageVisibleAndArchivingHidesItAgain() {
        String s = slug();
        UUID id = svc.createPage(editor, s, "Privacy", BODY).id();
        ContentService.Page live = svc.setPageStatus(editor, id, "PUBLISHED");
        assertNotNull(live.publishedAt());
        assertEquals(BODY, svc.publicPage(s).body());
        assertNull(svc.publicPages().stream().filter(x -> x.slug().equals(s)).findFirst().orElseThrow().body(), "the list view carries no body text");
        svc.setPageStatus(editor, id, "ARCHIVED");
        assertEquals("PAGE_NOT_FOUND", fails(() -> svc.publicPage(s)).code());
    }

    @Test
    void publishingAgainKeepsTheOriginalPublishedTimeAndSameStatusIsANoOp() {
        UUID id = svc.createPage(editor, slug(), "Again", BODY).id();
        Instant first = svc.setPageStatus(editor, id, "PUBLISHED").publishedAt();
        svc.setPageStatus(editor, id, "PUBLISHED");
        assertEquals(first, svc.setPageStatus(editor, id, "PUBLISHED").publishedAt());
        assertEquals(2, svc.history(editor, "PAGE", id).size(), "CREATED and a single PUBLISHED");
    }

    @Test
    void aDuplicateSlugIsAConflictAndTheDatabaseEnforcesSlugRules() {
        String s = slug();
        svc.createPage(editor, s, "First", BODY);
        ApiException e = fails(() -> svc.createPage(editor, s, "Second", BODY));
        assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals("SLUG_EXISTS", e.code());
        assertThrows(DataAccessException.class, () -> jdbc.update("insert into content_pages (slug, title, body, created_by, updated_by) values ('Bad Slug!', 't', 'b', 'x', 'x')"));
    }

    @Test
    void editingAPageUpdatesItAndRecordsWhoDidIt() {
        UUID id = svc.createPage(editor, slug(), "Old title", BODY).id();
        ContentService.Page p = svc.updatePage(editor, id, "  New title ", "Fresh body text here");
        assertEquals("New title", p.title());
        assertEquals("Fresh body text here", p.body());
        assertEquals(editor.userId().toString(), jdbc.queryForObject("select updated_by from content_pages where id = ?", String.class, id));
        List<ContentService.Event> h = svc.history(editor, "PAGE", id);
        assertEquals(List.of("CREATED", "UPDATED"), h.stream().map(ContentService.Event::action).toList());
        assertEquals(editor.userId().toString(), h.get(0).actor());
        assertEquals("PAGE_NOT_FOUND", fails(() -> svc.updatePage(editor, UUID.randomUUID(), "t", BODY)).code());
        assertEquals("PAGE_NOT_FOUND", fails(() -> svc.setPageStatus(editor, UUID.randomUUID(), "PUBLISHED")).code());
    }

    @Test
    void thePublishLifecycleIsFullyAudited() {
        UUID id = svc.createPage(editor, slug(), "Audit", BODY).id();
        svc.setPageStatus(editor, id, "PUBLISHED");
        svc.setPageStatus(editor, id, "DRAFT");
        svc.setPageStatus(editor, id, "ARCHIVED");
        assertEquals(List.of("CREATED", "PUBLISHED", "UNPUBLISHED", "ARCHIVED"), svc.history(editor, "PAGE", id).stream().map(ContentService.Event::action).toList());
    }

    @Test
    void seededPagesArePublishedAtStartup() {
        assertTrue(svc.publicPages().stream().map(ContentService.Page::slug).toList().containsAll(List.of("about", "help", "shipping-and-returns")));
        assertEquals("About us", svc.publicPage("about").title());
    }

    // ---- banners ----

    private ContentService.Banner banner(String title, String placement, Instant from, Instant to, int sort) {
        return svc.createBanner(editor, title, "sub", "/img/a.png", "/shop", placement, from, to, sort);
    }

    @Test
    void aBannerIsOnlyLiveWhenPublishedAndInsideItsWindow() {
        String t = "win-" + UUID.randomUUID().toString().substring(0, 6);
        Instant now = Instant.now();
        UUID draft = banner(t + "-draft", "SHOP_TOP", null, null, 0).id();
        UUID live = banner(t + "-live", "SHOP_TOP", now.minus(Duration.ofHours(1)), now.plus(Duration.ofHours(1)), 0).id();
        UUID future = banner(t + "-future", "SHOP_TOP", now.plus(Duration.ofHours(1)), now.plus(Duration.ofHours(2)), 0).id();
        UUID expired = banner(t + "-expired", "SHOP_TOP", now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1)), 0).id();
        UUID open = banner(t + "-open", "SHOP_TOP", null, null, 0).id();
        for (UUID id : List.of(live, future, expired, open)) svc.setBannerStatus(editor, id, "PUBLISHED");
        List<String> shown = svc.liveBanners("SHOP_TOP").stream().map(ContentService.Banner::title).filter(x -> x.startsWith(t)).toList();
        assertTrue(shown.contains(t + "-live") && shown.contains(t + "-open"));
        assertFalse(shown.contains(t + "-draft"), "drafts are never shown");
        assertFalse(shown.contains(t + "-future"), "not started yet");
        assertFalse(shown.contains(t + "-expired"), "already ended");
        assertEquals(draft, svc.banners(editor, "DRAFT").stream().filter(b -> b.title().equals(t + "-draft")).findFirst().orElseThrow().id());
    }

    @Test
    void bannersAreFilteredByPlacementAndOrderedBySortOrder() {
        String t = "ord-" + UUID.randomUUID().toString().substring(0, 6);
        List<UUID> ids = new ArrayList<>();
        ids.add(banner(t + "-c", "HOME_STRIP", null, null, 30).id());
        ids.add(banner(t + "-a", "HOME_STRIP", null, null, 10).id());
        ids.add(banner(t + "-b", "HOME_STRIP", null, null, 20).id());
        ids.add(banner(t + "-hero", "HOME_HERO", null, null, 0).id());
        ids.forEach(id -> svc.setBannerStatus(editor, id, "PUBLISHED"));
        List<String> strip = svc.liveBanners("HOME_STRIP").stream().map(ContentService.Banner::title).filter(x -> x.startsWith(t)).toList();
        assertEquals(List.of(t + "-a", t + "-b", t + "-c"), strip);
        assertTrue(svc.liveBanners("HOME_HERO").stream().anyMatch(b -> b.title().equals(t + "-hero")));
        assertTrue(svc.liveBanners(null).stream().filter(b -> b.title().startsWith(t)).count() >= 4, "no placement means every placement");
        assertTrue(svc.liveBanners("  ").stream().filter(b -> b.title().startsWith(t)).count() >= 4);
    }

    @Test
    void aBannerWindowMustEndAfterItStarts() {
        Instant now = Instant.now();
        assertEquals("WINDOW_INVALID", fails(() -> banner("Bad window", "HOME_HERO", now, now, 0)).code());
        assertEquals("WINDOW_INVALID", fails(() -> banner("Bad window", "HOME_HERO", now, now.minusSeconds(1), 0)).code());
        assertDoesNotThrow(() -> banner("Fine window", "HOME_HERO", now, now.plusSeconds(1), 0));
        assertDoesNotThrow(() -> banner("Open ended start", "HOME_HERO", null, now, 0));
        assertDoesNotThrow(() -> banner("Open ended end", "HOME_HERO", now, null, 0));
    }

    @Test
    void bannerLinksAndImagesAreCheckedBeforeAnythingIsSaved() {
        int before = jdbc.queryForObject("select count(*) from banners", Integer.class);
        assertEquals("URL_INVALID", fails(() -> svc.createBanner(editor, "Bad link", null, "/i.png", "javascript:alert(1)", "HOME_HERO", null, null, 0)).code());
        assertEquals("URL_INVALID", fails(() -> svc.createBanner(editor, "Bad image", null, "http://x/i.png", "/shop", "HOME_HERO", null, null, 0)).code());
        assertEquals(before, jdbc.queryForObject("select count(*) from banners", Integer.class), "a rejected banner leaves no row behind");
        assertEquals(before, jdbc.queryForObject("select count(*) from banners", Integer.class));
    }

    @Test
    void theDatabaseLimitsSortOrderPlacementAndWindowToo() {
        assertThrows(DataAccessException.class, () -> jdbc.update("insert into banners (title, placement, sort_order, updated_by) values ('x', 'HOME_HERO', 5000, 'x')"));
        assertThrows(DataAccessException.class, () -> jdbc.update("insert into banners (title, placement, updated_by) values ('x', 'ELSEWHERE', 'x')"));
        assertThrows(DataAccessException.class, () -> jdbc.update("insert into banners (title, placement, starts_at, ends_at, updated_by) values ('x', 'HOME_HERO', now(), now() - interval '1 day', 'x')"));
    }

    @Test
    void editingAndUnpublishingABanner() {
        UUID id = banner("Before", "HOME_HERO", null, null, 1).id();
        svc.setBannerStatus(editor, id, "PUBLISHED");
        ContentService.Banner b = svc.updateBanner(editor, id, "After", "new sub", "/img/b.png", "/new", "SHOP_TOP", null, null, 2);
        assertEquals("After", b.title());
        assertEquals("SHOP_TOP", b.placement());
        assertEquals("PUBLISHED", b.status(), "editing keeps the publish state");
        svc.setBannerStatus(editor, id, "DRAFT");
        assertTrue(svc.liveBanners("SHOP_TOP").stream().noneMatch(x -> x.id().equals(id)));
        assertEquals("BANNER_NOT_FOUND", fails(() -> svc.updateBanner(editor, UUID.randomUUID(), "t", null, null, null, "HOME_HERO", null, null, 0)).code());
        assertEquals("BANNER_NOT_FOUND", fails(() -> svc.setBannerStatus(editor, UUID.randomUUID(), "PUBLISHED")).code());
        assertEquals(List.of("CREATED", "PUBLISHED", "UPDATED", "UNPUBLISHED"), svc.history(editor, "BANNER", id).stream().map(ContentService.Event::action).toList());
    }

    // ---- campaigns ----

    private static final String P1 = "00000000-0000-0000-0012-000000000004", P2 = "00000000-0000-0000-0012-000000000005";

    @Test
    void campaignProductIdsAreCleanedAndDeduplicated() {
        ContentService.Campaign c = svc.createCampaign(editor, "Summer", "Sale", null, null, List.of(" " + P1 + " ", P2, P1));
        assertEquals(List.of(P1, P2), c.productIds());
        assertTrue(svc.createCampaign(editor, "Empty", null, null, null, List.of()).productIds().isEmpty());
        assertTrue(svc.createCampaign(editor, "Null list", null, null, null, null).productIds().isEmpty());
    }

    @Test
    void invalidOrTooManyProductIdsAreRejected() {
        for (String bad : List.of("short", "has spaces in it", "id;drop table", "x".repeat(61), "")) assertEquals("PRODUCT_ID_INVALID", fails(() -> svc.createCampaign(editor, "Bad ids", null, null, null, List.of(bad))).code(), bad);
        assertEquals("PRODUCT_ID_INVALID", fails(() -> svc.createCampaign(editor, "Null id", null, null, null, java.util.Arrays.asList(P1, null))).code());
        List<String> max = new ArrayList<>(), tooMany = new ArrayList<>();
        for (int i = 0; i < 25; i++) { String id = String.format("00000000-0000-0000-0013-%012d", i); tooMany.add(id); if (i < 24) max.add(id); }
        assertEquals(24, svc.createCampaign(editor, "Exactly 24", null, null, null, max).productIds().size());
        assertEquals("TOO_MANY_PRODUCTS", fails(() -> svc.createCampaign(editor, "25 products", null, null, null, tooMany)).code());
    }

    @Test
    void campaignsFollowTheSamePublishAndWindowRules() {
        String t = "camp-" + UUID.randomUUID().toString().substring(0, 6);
        Instant now = Instant.now();
        UUID live = svc.createCampaign(editor, t + "-live", null, now.minusSeconds(60), now.plusSeconds(3600), List.of(P1)).id();
        UUID future = svc.createCampaign(editor, t + "-future", null, now.plusSeconds(3600), now.plusSeconds(7200), List.of(P1)).id();
        UUID draft = svc.createCampaign(editor, t + "-draft", null, null, null, List.of(P1)).id();
        svc.setCampaignStatus(editor, live, "PUBLISHED");
        svc.setCampaignStatus(editor, future, "PUBLISHED");
        List<String> shown = svc.liveCampaigns().stream().map(ContentService.Campaign::name).filter(n -> n.startsWith(t)).toList();
        assertEquals(List.of(t + "-live"), shown);
        assertEquals("CAMPAIGN_NOT_FOUND", fails(() -> svc.setCampaignStatus(editor, UUID.randomUUID(), "PUBLISHED")).code());
        assertEquals("CAMPAIGN_NOT_FOUND", fails(() -> svc.updateCampaign(editor, UUID.randomUUID(), "n", null, null, null, List.of())).code());
        assertEquals("WINDOW_INVALID", fails(() -> svc.createCampaign(editor, "Backwards", null, now, now.minusSeconds(5), List.of())).code());
        svc.updateCampaign(editor, draft, "Renamed", "d", null, null, List.of(P2));
        assertEquals(List.of(P2), svc.campaigns(editor, "DRAFT").stream().filter(c -> c.id().equals(draft)).findFirst().orElseThrow().productIds());
        assertEquals(List.of("CREATED", "UPDATED"), svc.history(editor, "CAMPAIGN", draft).stream().map(ContentService.Event::action).toList());
    }

    // ---- permission ----

    @Test
    void everyManagementOperationNeedsTheModerateProductsPermission() {
        UUID id = svc.createPage(editor, slug(), "Guarded", BODY).id();
        when(authz.post(anyString(), any(), eq(ContentService.Decision.class))).thenReturn(new ContentService.Decision(false, "no", "p"));
        for (Runnable call : List.<Runnable>of(() -> svc.pages(editor, null), () -> svc.createPage(editor, slug(), "t", BODY), () -> svc.updatePage(editor, id, "t", BODY), () -> svc.setPageStatus(editor, id, "PUBLISHED"),
                () -> svc.banners(editor, null), () -> svc.createBanner(editor, "t", null, null, null, "HOME_HERO", null, null, 0), () -> svc.setBannerStatus(editor, UUID.randomUUID(), "PUBLISHED"),
                () -> svc.campaigns(editor, null), () -> svc.createCampaign(editor, "n", null, null, null, List.of()), () -> svc.setCampaignStatus(editor, UUID.randomUUID(), "PUBLISHED"), () -> svc.history(editor, "PAGE", id))) {
            ApiException e = fails(call);
            assertEquals(HttpStatus.FORBIDDEN, e.status());
            assertEquals("PERMISSION_DENIED", e.code());
        }
        when(authz.post(anyString(), any(), eq(ContentService.Decision.class))).thenReturn(null);
        assertEquals("PERMISSION_DENIED", fails(() -> svc.pages(editor, null)).code());
        assertDoesNotThrow(() -> svc.publicPages(), "the storefront reads need no permission");
        assertDoesNotThrow(() -> svc.liveBanners(null));
        assertDoesNotThrow(() -> svc.liveCampaigns());
    }
}
