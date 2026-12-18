package com.shop.authz;

import com.shop.authz.engine.PolicyEngine;
import com.shop.authz.engine.PolicyEngine.Policy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PolicyEngineTest {

    private static final Policy ADMIN_USERS = new Policy("ADMIN_MANAGE_USERS_NON_PRIVILEGED", "ALLOW",
            Map.of("subject.userType", "ADMIN", "target.userType", List.of("CUSTOMER", "SELLER")));
    private static final Policy ADMIN_READ_ONLY = new Policy("ADMIN_VIEW_ORDERS_READ_ONLY", "ALLOW",
            Map.of("subject.userType", "ADMIN", "request.method", List.of("GET")));

    @Test
    void adminMayManageCustomersButNotAdmins() {
        assertTrue(PolicyEngine.evaluate(List.of(ADMIN_USERS), Map.of("subject.userType", "ADMIN", "target.userType", "CUSTOMER")).allowed());
        var d = PolicyEngine.evaluate(List.of(ADMIN_USERS), Map.of("subject.userType", "ADMIN", "target.userType", "ADMIN"));
        assertFalse(d.allowed());
        assertEquals("POLICY_RESTRICTION", d.reason());
    }

    @Test
    void adminOrderMonitoringIsReadOnly() {
        assertTrue(PolicyEngine.evaluate(List.of(ADMIN_READ_ONLY), Map.of("subject.userType", "ADMIN", "request.method", "GET")).allowed());
        assertFalse(PolicyEngine.evaluate(List.of(ADMIN_READ_ONLY), Map.of("subject.userType", "ADMIN", "request.method", "DELETE")).allowed());
    }

    @Test
    void policyForAdminDoesNotRestrictSuperAdmin() {
        var d = PolicyEngine.evaluate(List.of(ADMIN_USERS), Map.of("subject.userType", "SUPER_ADMIN", "target.userType", "ADMIN"));
        assertTrue(d.allowed());
        assertEquals("ALLOWED_BY_ROLE", d.reason());
    }

    @Test
    void denyAlwaysWinsOverAllow() {
        Policy deny = new Policy("NO_BIG_REFUNDS", "DENY", Map.of("subject.userType", "ADMIN", "amount", Map.of("gte", 100000)));
        Policy allow = new Policy("ADMIN_REFUNDS", "ALLOW", Map.of("subject.userType", "ADMIN"));
        var attrs = Map.<String, Object>of("subject.userType", "ADMIN", "amount", 150000);
        var d = PolicyEngine.evaluate(List.of(allow, deny), attrs);
        assertFalse(d.allowed());
        assertEquals("NO_BIG_REFUNDS", d.policy());
        assertTrue(PolicyEngine.evaluate(List.of(allow, deny), Map.of("subject.userType", "ADMIN", "amount", 500)).allowed());
    }

    @Test
    void operatorsAndCollections() {
        assertTrue(PolicyEngine.matchValue(Map.of("ne", "ADMIN"), "CUSTOMER"));
        assertFalse(PolicyEngine.matchValue(Map.of("ne", "ADMIN"), "ADMIN"));
        assertTrue(PolicyEngine.matchValue(Map.of("exists", true), "x"));
        assertFalse(PolicyEngine.matchValue(Map.of("exists", true), null));
        assertTrue(PolicyEngine.matchValue("ADMIN", List.of("SELLER", "ADMIN")));   // actual collection
        assertFalse(PolicyEngine.matchValue("ADMIN", null));
        assertTrue(PolicyEngine.matchValue(Map.of("lte", 10), 7));
    }

    @Test
    void noPoliciesMeansRoleGrantStands() {
        assertTrue(PolicyEngine.evaluate(List.of(), Map.of()).allowed());
    }
}