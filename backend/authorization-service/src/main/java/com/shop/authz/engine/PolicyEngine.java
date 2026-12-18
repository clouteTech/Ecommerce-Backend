package com.shop.authz.engine;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * ABAC evaluation (pure logic, no I/O).
 * <p>Policy condition = JSON object of attribute-path -> expectation. Expectation may be a scalar (equals),
 * an array (any-of) or an object with one operator: ne, in, gte, lte, exists.
 * Keys starting with "subject." decide whether the policy <em>applies</em> to the caller; the other keys are the
 * restriction. Semantics: a matching in-scope DENY always wins; if at least one in-scope ALLOW exists, one of them
 * must match, otherwise the request is refused; with no in-scope policy the RBAC grant stands.</p>
 */
public final class PolicyEngine {
    private PolicyEngine() {}

    public record Policy(String code, String effect, Map<String, Object> condition) {}
    public record Decision(boolean allowed, String reason, String policy) {
        public static Decision allow(String reason, String policy) { return new Decision(true, reason, policy); }
        public static Decision deny(String reason, String policy) { return new Decision(false, reason, policy); }
    }

    public static Decision evaluate(List<Policy> policies, Map<String, Object> attrs) {
        boolean anyAllowInScope = false;
        String matchedAllow = null;
        for (Policy p : policies) {
            if (!subjectMatches(p.condition(), attrs)) continue;
            boolean restrictionMatches = restrictionMatches(p.condition(), attrs);
            if ("DENY".equals(p.effect())) {
                if (restrictionMatches) return Decision.deny("DENIED_BY_POLICY", p.code());
            } else {
                anyAllowInScope = true;
                if (restrictionMatches && matchedAllow == null) matchedAllow = p.code();
            }
        }
        if (anyAllowInScope && matchedAllow == null) return Decision.deny("POLICY_RESTRICTION", null);
        return Decision.allow(matchedAllow != null ? "ALLOWED_BY_POLICY" : "ALLOWED_BY_ROLE", matchedAllow);
    }

    static boolean subjectMatches(Map<String, Object> cond, Map<String, Object> attrs) {
        return cond.entrySet().stream().filter(e -> e.getKey().startsWith("subject."))
                .allMatch(e -> matchValue(e.getValue(), attrs.get(e.getKey())));
    }

    static boolean restrictionMatches(Map<String, Object> cond, Map<String, Object> attrs) {
        return cond.entrySet().stream().filter(e -> !e.getKey().startsWith("subject."))
                .allMatch(e -> matchValue(e.getValue(), attrs.get(e.getKey())));
    }

    @SuppressWarnings("unchecked")
    public static boolean matchValue(Object expected, Object actual) {
        if (expected instanceof Map<?, ?> m) {
            Map<String, Object> op = (Map<String, Object>) m;
            if (op.containsKey("exists")) return Boolean.parseBoolean(String.valueOf(op.get("exists"))) == (actual != null);
            if (op.containsKey("ne")) return !matchValue(op.get("ne"), actual);
            if (op.containsKey("in")) return matchValue(op.get("in"), actual);
            if (op.containsKey("gte")) return actual != null && num(actual) >= num(op.get("gte"));
            if (op.containsKey("lte")) return actual != null && num(actual) <= num(op.get("lte"));
            return false;
        }
        if (actual == null) return false;
        if (actual instanceof Collection<?> c) return c.stream().anyMatch(a -> matchValue(expected, a));
        if (expected instanceof Collection<?> c) return c.stream().anyMatch(e -> String.valueOf(e).equals(String.valueOf(actual)));
        return String.valueOf(expected).equals(String.valueOf(actual));
    }

    private static double num(Object o) { return Double.parseDouble(String.valueOf(o)); }
}