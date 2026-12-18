package com.shop.common.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** JWT and internal-key authentication: valid, expired, tampered, wrong-secret and missing credentials. */
class SecurityFiltersTest {

    private static final String SECRET = "unit-test-secret-unit-test-secret-1234";
    private final JwtService jwt = new JwtService(SECRET, 300);
    private final FilterChain chain = mock(FilterChain.class);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private Authentication run(String authorization) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/customer/x");
        if (authorization != null) req.addHeader("Authorization", authorization);
        new JwtAuthFilter(jwt).doFilter(req, new MockHttpServletResponse(), chain);
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Test
    void validBearerTokenAuthenticatesWithRolePrefixedAuthorities() throws Exception {
        UUID id = UUID.randomUUID();
        Authentication a = run("Bearer " + jwt.issue(id, "ADMIN", List.of("ADMIN", "SUPER_ADMIN")));
        assertNotNull(a);
        AuthUser principal = (AuthUser) a.getPrincipal();
        assertEquals(id, principal.userId());
        assertEquals("ADMIN", principal.userType());
        assertTrue(a.getAuthorities().stream().anyMatch(g -> g.getAuthority().equals("ROLE_ADMIN")));
        assertTrue(a.getAuthorities().stream().anyMatch(g -> g.getAuthority().equals("ROLE_SUPER_ADMIN")));
    }

    @Test
    void missingAuthorizationHeaderStaysAnonymousButContinuesTheChain() throws Exception {
        assertNull(run(null));
        verify(chain).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        String expired = new JwtService(SECRET, -30).issue(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
        assertNull(run("Bearer " + expired));
    }

    @Test
    void tokenSignedWithAnotherSecretIsRejected() throws Exception {
        String forged = new JwtService("a-completely-different-secret-value-9999", 300)
                .issue(UUID.randomUUID(), "SUPER_ADMIN", List.of("SUPER_ADMIN"));
        assertNull(run("Bearer " + forged));
    }

    @Test
    void tamperedPayloadIsRejected() throws Exception {
        String token = jwt.issue(UUID.randomUUID(), "CUSTOMER", List.of("CUSTOMER"));
        String[] parts = token.split("\\.");
        String evilPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\",\"userType\":\"SUPER_ADMIN\",\"roles\":[\"SUPER_ADMIN\"]}").getBytes());
        assertNull(run("Bearer " + parts[0] + "." + evilPayload + "." + parts[2]));
    }

    @Test
    void garbageAndNonBearerSchemesAreIgnored() throws Exception {
        assertNull(run("Bearer not-a-jwt"));
        assertNull(run("Bearer "));
        assertNull(run("Basic dXNlcjpwYXNz"));
    }

    @Test
    void tokenWithoutRolesClaimGetsNoAuthorities() throws Exception {
        String token = io.jsonwebtoken.Jwts.builder().subject(UUID.randomUUID().toString()).claim("userType", "GUEST")
                .expiration(java.util.Date.from(java.time.Instant.now().plusSeconds(60)))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(SECRET.getBytes())).compact();
        Authentication a = run("Bearer " + token);
        assertNotNull(a);
        assertTrue(a.getAuthorities().isEmpty());
    }

    @Test
    void jwtServiceExposesTtlAndRejectsNonUuidSubject() {
        assertEquals(300, jwt.accessTtlSeconds());
        String token = io.jsonwebtoken.Jwts.builder().subject("not-a-uuid")
                .expiration(java.util.Date.from(java.time.Instant.now().plusSeconds(60)))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(SECRET.getBytes())).compact();
        assertThrows(IllegalArgumentException.class, () -> jwt.parse(token));
    }

    // ---- InternalKeyFilter ----

    private Authentication runInternal(String path, String key) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        if (key != null) req.addHeader("X-Internal-Key", key);
        new InternalKeyFilter("shared-internal-key-0123456789").doFilter(req, new MockHttpServletResponse(), chain);
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Test
    void correctInternalKeyGrantsRoleInternalOnInternalPaths() throws Exception {
        Authentication a = runInternal("/api/internal/stock", "shared-internal-key-0123456789");
        assertNotNull(a);
        assertTrue(a.getAuthorities().stream().anyMatch(g -> g.getAuthority().equals("ROLE_INTERNAL")));
    }

    @Test
    void wrongOrMissingInternalKeyGrantsNothing() throws Exception {
        assertNull(runInternal("/api/internal/stock", "wrong-key-wrong-key-wrong"));
        assertNull(runInternal("/api/internal/stock", null));
    }

    @Test
    void internalKeyIsIgnoredOutsideInternalPaths() throws Exception {
        assertNull(runInternal("/api/customer/orders", "shared-internal-key-0123456789"));
    }

    @Test
    void shortOrMissingInternalKeyFailsStartup() {
        assertThrows(IllegalStateException.class, () -> new InternalKeyFilter("short"));
        assertThrows(IllegalStateException.class, () -> new InternalKeyFilter(null));
    }
}
