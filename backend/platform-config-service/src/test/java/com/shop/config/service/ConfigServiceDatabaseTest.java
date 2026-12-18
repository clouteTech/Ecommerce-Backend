package com.shop.config.service;

import com.shop.common.client.InternalClient;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real PostgreSQL + the real migrations: validation, the two-person approval rule, feature-flag rollout and the events other services depend on. */
@Testcontainers
class ConfigServiceDatabaseTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static JdbcTemplate jdbc;

    InternalClient authz = mock(InternalClient.class);
    ConfigService svc;
    final AuthUser alice = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN")), bob = new AuthUser(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
    }

    @BeforeEach
    void setUp() {
        svc = new ConfigService(jdbc, authz);
        when(authz.post(anyString(), any(), eq(ConfigService.Decision.class))).thenReturn(new ConfigService.Decision(true, "ok", "p"));
    }

    private static String uniq(String p) { return p + "." + UUID.randomUUID().toString().substring(0, 8); }
    private int count(String sql, Object... a) { return jdbc.queryForObject(sql, Integer.class, a); }

    private String setting(String type, String value) {
        String k = uniq("t.setting"); jdbc.update("insert into platform_settings (setting_key, setting_value, value_type, description) values (?, ?, ?, 'test')", k, value, type); return k;
    }
    private String system(String type, String value, boolean approval) {
        String k = uniq("t.system"); jdbc.update("insert into system_configurations (config_key, config_value, category, value_type, requires_approval) values (?, ?, 'OTHER', ?, ?)", k, value, type, approval); return k;
    }
    private String security(String type, String value, Integer min, Integer max) {
        String k = uniq("t.sec"); jdbc.update("insert into security_configurations (config_key, config_value, value_type, min_value, max_value, description) values (?, ?, ?, ?, ?, 'test')", k, value, type, min, max); return k;
    }
    private ApiException fails(Runnable r) { return assertThrows(ApiException.class, r::run); }
    private Map<String, Object> lastEvent(String type, String key) {
        return jdbc.queryForMap("select payload::text as p, aggregate_id from outbox_events where event_type = ? and payload->>'key' = ? order by created_at desc limit 1", type, key);
    }

    // ---- schema and seed ----

    @Test
    void migrationsCreateTheTablesAndSeedTheDocumentedDefaults() {
        assertEquals("18", svc.value("tax.gst_percent").orElseThrow());
        assertEquals("7", svc.value("settlement.hold_days").orElseThrow());
        assertEquals("5", svc.value("loyalty.points_per_100").orElseThrow());
        assertEquals("MarketHub", svc.value("site.name").orElseThrow());
        assertTrue(svc.flag("terms_required_at_checkout", null).orElseThrow());
        assertTrue(count("select count(*) from security_configurations") >= 3);
    }

    @Test
    void taxAndPaymentAttemptsAreSeededAsApprovalRequired() {
        assertTrue(jdbc.queryForObject("select requires_approval from system_configurations where config_key = 'tax.gst_percent'", Boolean.class));
        assertTrue(jdbc.queryForObject("select requires_approval from system_configurations where config_key = 'payment.max_attempts'", Boolean.class));
        assertFalse(jdbc.queryForObject("select requires_approval from system_configurations where config_key = 'shipping.fee_per_seller'", Boolean.class));
    }

    // ---- permission ----

    @Test
    void everyOperationNeedsTheManagePlatformConfigPermission() {
        when(authz.post(anyString(), any(), eq(ConfigService.Decision.class))).thenReturn(new ConfigService.Decision(false, "no", "p"));
        UUID anyId = UUID.randomUUID();
        for (Runnable call : List.<Runnable>of(() -> svc.settings(alice), () -> svc.system(alice), () -> svc.security(alice), () -> svc.flags(alice), () -> svc.requests(alice, null),
                () -> svc.setSetting(alice, "site.name", "X"), () -> svc.setFlag(alice, "reviews_enabled", false, 0), () -> svc.createFlag(alice, "new_flag_x", "desc", true),
                () -> svc.changeSystem(alice, "returns.window_days", "9", null), () -> svc.changeSecurity(alice, "security.lockout_minutes", "20", null), () -> svc.decide(alice, anyId, true, null))) {
            ApiException e = fails(call);
            assertEquals(HttpStatus.FORBIDDEN, e.status());
            assertEquals("PERMISSION_DENIED", e.code());
        }
        assertEquals("MarketHub", svc.value("site.name").orElseThrow(), "nothing was changed");
    }

    @Test
    void aMissingAuthorizationAnswerFailsClosed() {
        when(authz.post(anyString(), any(), eq(ConfigService.Decision.class))).thenReturn(null);
        assertEquals("PERMISSION_DENIED", fails(() -> svc.settings(alice)).code());
    }

    @Test
    void listingsReturnTheSeededRows() {
        assertTrue(svc.settings(alice).stream().anyMatch(m -> "site.name".equals(m.get("key"))));
        assertTrue(svc.system(alice).stream().anyMatch(m -> "tax.gst_percent".equals(m.get("key")) && Boolean.TRUE.equals(m.get("requiresApproval"))));
        assertTrue(svc.security(alice).stream().anyMatch(m -> "security.login_max_attempts".equals(m.get("key"))));
        assertTrue(svc.flags(alice).stream().anyMatch(m -> "reviews_enabled".equals(m.get("key"))));
    }

    // ---- direct settings ----

    @Test
    void aSettingChangeIsAppliedTrimmedAttributedAndAnnounced() {
        String k = setting("STRING", "old banner");
        Map<String, Object> r = svc.setSetting(alice, k, "  new banner  ");
        assertEquals(true, r.get("applied"));
        assertEquals("new banner", svc.value(k).orElseThrow());
        assertEquals(alice.userId().toString(), jdbc.queryForObject("select updated_by from platform_settings where setting_key = ?", String.class, k));
        String payload = (String) lastEvent("ConfigChanged", "setting:" + k).get("p");
        assertTrue(payload.contains("\"oldValue\": \"old banner\"") && payload.contains("\"newValue\": \"new banner\"") && payload.contains(alice.userId().toString()), payload);
    }

    @Test
    void unknownSettingsAreRejected() {
        ApiException e = fails(() -> svc.setSetting(alice, "no.such.key", "x"));
        assertEquals(HttpStatus.NOT_FOUND, e.status());
        assertEquals("SETTING_NOT_FOUND", e.code());
    }

    @Test
    void numberSettingsRejectTextNegativesAndBlankValues() {
        String k = setting("NUMBER", "10");
        assertEquals("INVALID_VALUE", fails(() -> svc.setSetting(alice, k, "ten")).code());
        assertEquals("INVALID_VALUE", fails(() -> svc.setSetting(alice, k, "-1")).code());
        assertEquals("INVALID_VALUE", fails(() -> svc.setSetting(alice, k, null)).code());
        assertEquals("INVALID_VALUE", fails(() -> svc.setSetting(alice, k, "9".repeat(501))).code());
        assertEquals("10", svc.value(k).orElseThrow(), "rejected values never reach the database");
        assertDoesNotThrow(() -> svc.setSetting(alice, k, "0"));
        assertDoesNotThrow(() -> svc.setSetting(alice, k, "12.50"));
        assertEquals("12.50", svc.value(k).orElseThrow(), "decimal text is kept exactly as entered");
    }

    @Test
    void booleanSettingsAcceptOnlyTrueOrFalse() {
        String k = setting("BOOLEAN", "false");
        for (String bad : List.of("yes", "TRUE", "1", "")) assertEquals("INVALID_VALUE", fails(() -> svc.setSetting(alice, k, bad)).code(), bad);
        assertDoesNotThrow(() -> svc.setSetting(alice, k, "true"));
    }

    @Test
    void eventsEscapeQuotesInValues() {
        String k = setting("STRING", "plain");
        svc.setSetting(alice, k, "say \"hi\" \\ bye");
        assertEquals("say \"hi\" \\ bye", jdbc.queryForObject("select payload->>'newValue' from outbox_events where event_type = 'ConfigChanged' and payload->>'key' = ?", String.class, "setting:" + k));
    }

    // ---- feature flags ----

    @Test
    void flagsCanBeCreatedOnceAndTheEventHasNoOldValue() {
        String k = "flag_" + UUID.randomUUID().toString().substring(0, 8).replace("-", "");
        Map<String, Object> r = svc.createFlag(alice, k, "A new flag", false);
        assertEquals(false, r.get("enabled"));
        assertTrue(jdbc.queryForObject("select payload->'oldValue' is null or payload->>'oldValue' is null from outbox_events where event_type = 'ConfigChanged' and payload->>'key' = ?", Boolean.class, "flag:" + k));
        ApiException dup = fails(() -> svc.createFlag(bob, k, "Again", true));
        assertEquals(HttpStatus.CONFLICT, dup.status());
        assertEquals("FLAG_EXISTS", dup.code());
    }

    @Test
    void flagUpdatesValidateTheRolloutRange() {
        String k = "flag_" + UUID.randomUUID().toString().substring(0, 8);
        svc.createFlag(alice, k, "Range test", true);
        assertEquals("OUT_OF_RANGE", fails(() -> svc.setFlag(alice, k, true, -1)).code());
        assertEquals("OUT_OF_RANGE", fails(() -> svc.setFlag(alice, k, true, 101)).code());
        assertDoesNotThrow(() -> svc.setFlag(alice, k, true, 0));
        assertDoesNotThrow(() -> svc.setFlag(alice, k, true, 100));
        svc.setFlag(alice, k, false, 25);
        assertEquals(25, jdbc.queryForObject("select rollout_percent from feature_flags where flag_key = ?", Integer.class, k));
        assertTrue(((String) lastEvent("ConfigChanged", "flag:" + k).get("p")).contains("true/100"), "the event records the previous state");
        assertEquals("FLAG_NOT_FOUND", fails(() -> svc.setFlag(alice, "missing_flag", true, 10)).code());
    }

    @Test
    void theDatabaseItselfRefusesARolloutOutsideZeroToHundred() {
        assertThrows(DataAccessException.class, () -> jdbc.update("update feature_flags set rollout_percent = 150 where flag_key = 'reviews_enabled'"));
    }

    @Test
    void rolloutIsOffOnOrADeterministicSplitPerSubject() {
        String k = "flag_" + UUID.randomUUID().toString().substring(0, 8);
        svc.createFlag(alice, k, "Rollout test", true);
        assertEquals(Optional.empty(), svc.flag("flag_does_not_exist", "u1"), "an unknown flag is distinguishable from an off flag");
        svc.setFlag(alice, k, true, 100);
        assertEquals(Optional.of(true), svc.flag(k, null));
        svc.setFlag(alice, k, true, 0);
        assertEquals(Optional.of(false), svc.flag(k, "u1"));
        svc.setFlag(alice, k, false, 100);
        assertEquals(Optional.of(false), svc.flag(k, "u1"), "disabled beats rollout 100");
        svc.setFlag(alice, k, true, 50);
        boolean first = svc.flag(k, "customer-42").orElseThrow();
        for (int i = 0; i < 5; i++) assertEquals(first, svc.flag(k, "customer-42").orElseThrow(), "the same customer always gets the same answer");
        int on = 0;
        for (int i = 0; i < 1000; i++) if (svc.flag(k, "user-" + i).orElseThrow()) on++;
        assertTrue(on > 400 && on < 600, "a 50% rollout switches roughly half of the subjects on, got " + on);
    }

    // ---- system configuration ----

    @Test
    void anOrdinarySystemValueIsAppliedImmediately() {
        String k = system("NUMBER", "49.00", false);
        Map<String, Object> r = svc.changeSystem(alice, k, " 59.5 ", null);
        assertEquals(true, r.get("applied"));
        assertEquals("59.5", svc.value(k).orElseThrow());
        assertEquals(0, count("select count(*) from config_change_requests where target_key = ?", k));
        assertNotNull(lastEvent("ConfigChanged", k));
    }

    @Test
    void anApprovalRequiredValueWaitsForASecondPerson() {
        String k = system("NUMBER", "18", true);
        Map<String, Object> r = svc.changeSystem(alice, k, "12", "festival offer");
        assertEquals(false, r.get("applied"));
        assertNotNull(r.get("requestId"));
        assertEquals("18", svc.value(k).orElseThrow(), "the live value does not change before approval");
        Map<String, Object> req = jdbc.queryForMap("select * from config_change_requests where id = ?", r.get("requestId"));
        assertEquals("PENDING", req.get("status"));
        assertEquals("18", req.get("old_value"));
        assertEquals("12", req.get("new_value"));
        assertEquals(alice.userId().toString(), req.get("requested_by"));
        assertEquals("festival offer", req.get("reason"));
        assertNotNull(lastEvent("ConfigChangeRequested", k));
    }

    @Test
    void sendingTheSameValueOrASecondRequestForTheSameKeyIsRefused() {
        String k = system("NUMBER", "5", true);
        assertEquals("NO_CHANGE", fails(() -> svc.changeSystem(alice, k, "5", null)).code());
        svc.changeSystem(alice, k, "6", null);
        ApiException e = fails(() -> svc.changeSystem(bob, k, "7", null));
        assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals("REQUEST_PENDING", e.code());
        assertEquals(1, count("select count(*) from config_change_requests where target_key = ? and status = 'PENDING'", k));
    }

    @Test
    void systemChangesAreValidatedByTypeAndTheKeyMustExist() {
        String k = system("NUMBER", "5", false);
        assertEquals("INVALID_VALUE", fails(() -> svc.changeSystem(alice, k, "abc", null)).code());
        assertEquals("INVALID_VALUE", fails(() -> svc.changeSystem(alice, k, "-3", null)).code());
        assertEquals("CONFIG_NOT_FOUND", fails(() -> svc.changeSystem(alice, "no.such.config", "1", null)).code());
        assertEquals("5", svc.value(k).orElseThrow());
    }

    // ---- security configuration ----

    @Test
    void securityValuesRespectTheirMinimumAndMaximumInclusive() {
        String k = security("NUMBER", "5", 3, 10);
        ApiException low = fails(() -> svc.changeSecurity(alice, k, "2", null));
        assertEquals("OUT_OF_RANGE", low.code());
        assertTrue(low.getMessage().contains("minimum allowed is 3"), low.getMessage());
        ApiException high = fails(() -> svc.changeSecurity(alice, k, "11", null));
        assertEquals("OUT_OF_RANGE", high.code());
        assertTrue(high.getMessage().contains("maximum allowed is 10"), high.getMessage());
        assertEquals("INVALID_VALUE", fails(() -> svc.changeSecurity(alice, k, "five", null)).code());
        assertEquals(false, svc.changeSecurity(alice, k, "3", "tighten").get("applied"), "the lower bound itself is allowed");
    }

    @Test
    void securityUpperBoundaryAndBooleanTypeAreChecked() {
        String num = security("NUMBER", "5", 3, 10), bool = security("BOOLEAN", "true", null, null);
        assertEquals(false, svc.changeSecurity(alice, num, "10", null).get("applied"));
        assertEquals("INVALID_VALUE", fails(() -> svc.changeSecurity(alice, bool, "maybe", null)).code());
        assertEquals(false, svc.changeSecurity(alice, bool, "false", null).get("applied"));
    }

    @Test
    void securityValuesNeverChangeWithoutApproval() {
        String k = security("NUMBER", "5", 3, 10);
        svc.changeSecurity(alice, k, "8", null);
        assertEquals("5", svc.value(k).orElseThrow());
    }

    // ---- approvals ----

    private UUID pendingSystemRequest(String key, String to, AuthUser by) { return (UUID) svc.changeSystem(by, key, to, "because").get("requestId"); }

    @Test
    void aSecondAdministratorCanApproveAndTheValueGoesLive() {
        String k = system("NUMBER", "18", true);
        UUID id = pendingSystemRequest(k, "12", alice);
        Map<String, Object> r = svc.decide(bob, id, true, "ok");
        assertEquals("APPROVED", r.get("status"));
        assertEquals("12", svc.value(k).orElseThrow());
        Map<String, Object> req = jdbc.queryForMap("select status, decided_by, decided_at from config_change_requests where id = ?", id);
        assertEquals("APPROVED", req.get("status"));
        assertEquals(bob.userId().toString(), req.get("decided_by"));
        assertNotNull(req.get("decided_at"));
        assertTrue(((String) lastEvent("ConfigChanged", k).get("p")).contains("\"newValue\": \"12\""));
        assertNotNull(lastEvent("ConfigChangeApproved", k));
        assertEquals(bob.userId().toString(), jdbc.queryForObject("select updated_by from system_configurations where config_key = ?", String.class, k));
    }

    @Test
    void nobodyCanApproveOrRejectTheirOwnRequest() {
        String k = system("NUMBER", "18", true);
        UUID id = pendingSystemRequest(k, "12", alice);
        ApiException approve = fails(() -> svc.decide(alice, id, true, null));
        assertEquals(HttpStatus.FORBIDDEN, approve.status());
        assertEquals("SELF_APPROVAL", approve.code());
        assertEquals("SELF_APPROVAL", fails(() -> svc.decide(alice, id, false, "changed my mind")).code());
        assertEquals("PENDING", jdbc.queryForObject("select status from config_change_requests where id = ?", String.class, id));
        assertEquals("18", svc.value(k).orElseThrow());
    }

    @Test
    void theDatabaseAlsoEnforcesTheTwoPersonRule() {
        String k = system("NUMBER", "18", true);
        UUID id = pendingSystemRequest(k, "12", alice);
        assertThrows(DataAccessException.class, () -> jdbc.update("update config_change_requests set status = 'APPROVED', decided_by = requested_by where id = ?", id));
    }

    @Test
    void aRejectionNeedsAnExplanationAndLeavesTheValueAlone() {
        String k = system("NUMBER", "18", true);
        UUID id = pendingSystemRequest(k, "12", alice);
        assertEquals("NOTE_REQUIRED", fails(() -> svc.decide(bob, id, false, null)).code());
        assertEquals("NOTE_REQUIRED", fails(() -> svc.decide(bob, id, false, "  ok ")).code(), "two visible characters is not an explanation");
        Map<String, Object> r = svc.decide(bob, id, false, "Too low for this quarter");
        assertEquals("REJECTED", r.get("status"));
        assertEquals("18", svc.value(k).orElseThrow());
        assertEquals("Too low for this quarter", jdbc.queryForObject("select reason from config_change_requests where id = ?", String.class, id));
        assertNotNull(lastEvent("ConfigChangeRejected", k));
        assertEquals(0, count("select count(*) from outbox_events where event_type = 'ConfigChanged' and payload->>'key' = ?", k), "a rejection announces no change");
    }

    @Test
    void aDecisionCanOnlyBeMadeOnce() {
        String k = system("NUMBER", "18", true);
        UUID id = pendingSystemRequest(k, "12", alice);
        svc.decide(bob, id, true, null);
        ApiException e = fails(() -> svc.decide(bob, id, true, null));
        assertEquals(HttpStatus.CONFLICT, e.status());
        assertEquals("ALREADY_DECIDED", e.code());
        assertEquals("REQUEST_NOT_FOUND", fails(() -> svc.decide(bob, UUID.randomUUID(), true, null)).code());
    }

    @Test
    void approvingASecurityRequestUpdatesTheSecurityTable() {
        String k = security("NUMBER", "5", 3, 10);
        UUID id = (UUID) svc.changeSecurity(alice, k, "9", null).get("requestId");
        svc.decide(bob, id, true, null);
        assertEquals("9", svc.value(k).orElseThrow());
        assertEquals("9", jdbc.queryForObject("select config_value from security_configurations where config_key = ?", String.class, k));
    }

    @Test
    void afterADecisionANewRequestForTheSameKeyIsAllowedAgain() {
        String k = system("NUMBER", "1", true);
        svc.decide(bob, pendingSystemRequest(k, "2", alice), true, null);
        assertDoesNotThrow(() -> pendingSystemRequest(k, "3", alice));
    }

    @Test
    void requestListsCanBeFilteredByStatus() {
        String k = system("NUMBER", "1", true);
        UUID id = pendingSystemRequest(k, "2", alice);
        assertTrue(svc.requests(alice, "PENDING").stream().anyMatch(m -> id.equals(m.get("id"))));
        assertTrue(svc.requests(alice, null).stream().anyMatch(m -> id.equals(m.get("id"))));
        assertTrue(svc.requests(alice, "APPROVED").stream().noneMatch(m -> id.equals(m.get("id"))));
        assertTrue(svc.requests(alice, "pending").isEmpty(), "status names are case-sensitive");
        svc.decide(bob, id, true, null);
        assertTrue(svc.requests(alice, "PENDING").stream().noneMatch(m -> id.equals(m.get("id"))));
    }

    // ---- consumer reads ----

    @Test
    void valuesAreFoundAcrossAllThreeTablesAndMissingKeysAreEmpty() {
        assertEquals("true", svc.value("security.require_admin_mfa").orElseThrow());
        assertEquals("INR", svc.value("site.currency").orElseThrow());
        assertEquals(Optional.empty(), svc.value("nothing.here"));
        assertEquals(Optional.empty(), svc.value("x'; drop table platform_settings; --"));
        assertEquals("INR", svc.value("site.currency").orElseThrow(), "the table survived");
    }

    @Test
    void thePublicViewListsSettingsAndFlagsButNeverSecurityOrSystemValues() {
        Map<String, Object> view = svc.publicView("someone");
        @SuppressWarnings("unchecked") Map<String, String> settings = (Map<String, String>) view.get("settings");
        @SuppressWarnings("unchecked") Map<String, Boolean> flags = (Map<String, Boolean>) view.get("flags");
        assertEquals("MarketHub", settings.get("site.name"));
        assertTrue(flags.containsKey("reviews_enabled"));
        assertFalse(settings.containsKey("tax.gst_percent"), "system configuration is not public");
        assertFalse(settings.containsKey("security.login_max_attempts"), "security configuration is not public");
        assertFalse(settings.keySet().stream().anyMatch(s -> s.contains("secret") || s.contains("password")));
    }

    // ---- health service ----

    @Test
    void healthCheckIsAdminOnlyAndCoversEveryServiceOnUniquePorts() {
        HealthService health = new HealthService(authz);
        when(authz.post(anyString(), any(), eq(HealthService.Decision.class))).thenReturn(new HealthService.Decision(false, "no", "p"));
        assertEquals("PERMISSION_DENIED", fails(() -> health.check(alice)).code());
        when(authz.post(anyString(), any(), eq(HealthService.Decision.class))).thenReturn(null);
        assertEquals(HttpStatus.FORBIDDEN, fails(() -> health.check(alice)).status());
        assertEquals(HealthService.SERVICES.size(), HealthService.SERVICES.values().stream().distinct().count(), "no two services share a port");
        assertTrue(HealthService.SERVICES.size() >= 23);
        assertTrue(HealthService.SERVICES.containsKey("api-gateway") && HealthService.SERVICES.containsKey("platform-config"));
    }

    @Test
    void jsonHelperEscapesAndHandlesNull() {
        assertEquals("null", ConfigService.json(null));
        assertEquals("\"a\\\"b\\\\c\"", ConfigService.json("a\"b\\c"));
    }
}
