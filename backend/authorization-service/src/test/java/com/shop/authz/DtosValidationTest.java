package com.shop.authz;

import com.shop.authz.api.Dtos.*;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class DtosValidationTest {
    private final Validator v = Validation.buildDefaultValidatorFactory().getValidator();
    private java.util.Set<String> bad(Object o) { return v.validate(o).stream().map(x -> x.getPropertyPath().toString()).collect(Collectors.toSet()); }

    @ParameterizedTest @ValueSource(strings = {"ab", "lowercase", "1STARTS_DIGIT", "HAS-DASH", "HAS SPACE", ""})
    void roleCodeRejectsNonUpperSnakeCase(String code) { assertThat(bad(new RoleRequest(code, "n"))).contains("code"); }
    @Test void roleCodeLengthBoundaries() {
        assertThat(v.validate(new RoleRequest("ABC", "n"))).isEmpty(); assertThat(v.validate(new RoleRequest("A" + "B".repeat(39), "n"))).isEmpty();
        assertThat(bad(new RoleRequest("A" + "B".repeat(40), "n"))).contains("code");
    }
    @Test void roleNameMaxIs80() { assertThat(v.validate(new RoleRequest("ABC", "n".repeat(80)))).isEmpty(); assertThat(bad(new RoleRequest("ABC", "n".repeat(81)))).contains("name"); }
    @Test void roleUpdateStatusMustBeActiveOrInactiveWhenGiven() {
        assertThat(v.validate(new RoleUpdate("n", null))).isEmpty(); assertThat(v.validate(new RoleUpdate("n", "INACTIVE"))).isEmpty(); assertThat(bad(new RoleUpdate("n", "active"))).contains("status");
    }
    @Test void permissionCodeAllows60CharsButNot61() {
        assertThat(v.validate(new PermissionRequest("A" + "B".repeat(59), "d", false))).isEmpty(); assertThat(bad(new PermissionRequest("A" + "B".repeat(60), "d", false))).contains("code");
    }
    @Test void policyPriorityBoundaries() {
        Map<String, Object> c = Map.of("a", 1);
        assertThat(v.validate(new PolicyRequest("POL", "PERM", "ALLOW", c, 0))).isEmpty(); assertThat(v.validate(new PolicyRequest("POL", "PERM", "DENY", c, 10000))).isEmpty();
        assertThat(bad(new PolicyRequest("POL", "PERM", "ALLOW", c, -1))).contains("priority"); assertThat(bad(new PolicyRequest("POL", "PERM", "ALLOW", c, 10001))).contains("priority");
        assertThat(bad(new PolicyRequest("POL", "PERM", "allow", c, 1))).contains("effect"); assertThat(bad(new PolicyRequest("POL", "PERM", "ALLOW", Map.of(), 1))).contains("condition");
    }
    @Test void assignAndCheckRequestsRequireIds() {
        assertThat(bad(new AssignRequest(null, null))).containsExactlyInAnyOrder("userId", "roleId");
        assertThat(bad(new CheckRequest(null, null, " ", null))).containsExactlyInAnyOrder("userId", "permission");
        assertThat(v.validate(new CheckRequest(UUID.randomUUID(), null, "X", null))).isEmpty();
    }
    @Test void setPermissionsRejectsNullAndBlankElements() {
        assertThat(bad(new SetPermissions(null))).contains("permissionCodes"); assertThat(v.validate(new SetPermissions(List.of()))).isEmpty(); assertThat(v.validate(new SetPermissions(List.of(" ")))).isNotEmpty();
    }
}
