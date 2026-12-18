package com.shop.gateway;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Authentication + coarse authorization at the edge.
 * <ul>
 *   <li>Public paths pass through (login, registration, catalogue browsing, health, docs).</li>
 *   <li>Everything else needs a valid Bearer JWT; trusted X-User-* headers are then added for downstream services.</li>
 *   <li>Portal prefixes are role-gated here; fine-grained permission checks (RBAC/ABAC) are made by the
 *       owning service through the Authorization Service.</li>
 * </ul>
 */
@Component
public class JwtAuthGatewayFilter implements GlobalFilter, Ordered {

    private final SecretKey key;

    public JwtAuthGatewayFilter(GatewayProps props) {
        if (props.jwtSecret() == null || props.jwtSecret().length() < 32)
            throw new IllegalStateException("JWT_SECRET must be at least 32 characters");
        this.key = Keys.hmacShaKeyFor(props.jwtSecret().getBytes(StandardCharsets.UTF_8));
    }

    /** Role gates by URL prefix: first match wins. */
    private static final List<PathRule> RULES = List.of(
            new PathRule("/api/super-admin/", List.of("SUPER_ADMIN")),
            new PathRule("/api/admin/", List.of("ADMIN", "SUPER_ADMIN")),
            new PathRule("/api/seller/", List.of("SELLER")),
            new PathRule("/api/customer/", List.of("CUSTOMER")));

    record PathRule(String prefix, List<String> allowed) {}

    static boolean isPublic(HttpMethod method, String path) {
        if (path.startsWith("/api/auth/") && !path.equals("/api/auth/me") && !path.startsWith("/api/auth/sessions")) return true;
        if (path.startsWith("/api/invitations/")) return true;
        if (HttpMethod.POST.equals(method) && (path.equals("/api/guest/sessions") || path.equals("/api/guest/activity"))) return true; // anonymous visitor tracking (no personal data)
        if (HttpMethod.GET.equals(method) && path.startsWith("/api/content/")) return true; // published pages, banners and campaigns
        if (path.equals("/api/guest/cart") || path.startsWith("/api/guest/cart/")) return true; // signed-out visitor cart (guest session checked by cart-service)
        if (HttpMethod.GET.equals(method) && path.equals("/api/config/public")) return true;
        if (HttpMethod.GET.equals(method) && path.startsWith("/api/track/")) return true; // public parcel tracking by tracking number
        if (HttpMethod.POST.equals(method) && isPublicDeliveryEstimate(path)) return true; // pincode check and delivery estimates for guests (read-only)
        if (HttpMethod.POST.equals(method) && path.equals("/api/payments/webhook")) return true; // signed by the payment provider, not a user
        if (path.startsWith("/actuator/health") || path.startsWith("/swagger-ui") || path.startsWith("/docs/")
                || path.startsWith("/v3/api-docs") || path.startsWith("/webjars/")) return true;
        if (HttpMethod.OPTIONS.equals(method)) return true;
        boolean read = HttpMethod.GET.equals(method) || HttpMethod.HEAD.equals(method);
        return read && (path.startsWith("/api/catalog/") || path.startsWith("/api/search"));
    }

    /** /api/shipping/serviceability, /api/shipping/estimate and /api/shipping/products/{productId}/delivery-estimate; order endpoints stay protected. */
    static boolean isPublicDeliveryEstimate(String path) {
        return path.equals("/api/shipping/serviceability") || path.equals("/api/shipping/estimate") || path.matches("^/api/shipping/products/[A-Za-z0-9-]{1,60}/delivery-estimate$");
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        HttpMethod method = exchange.getRequest().getMethod();
        String header = exchange.getRequest().getHeaders().getFirst("Authorization");

        Claims claims = null;
        if (header != null && header.startsWith("Bearer ")) {
            try {
                claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(header.substring(7)).getPayload();
            } catch (JwtException | IllegalArgumentException e) {
                if (!isPublic(method, path)) return Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired token"));
            }
        }
        if (claims == null) {
            if (isPublic(method, path)) return chain.filter(exchange);
            return Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required"));
        }

        String userType = claims.get("userType", String.class);
        for (PathRule r : RULES) {
            if (path.startsWith(r.prefix()) && !r.allowed().contains(userType))
                return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN, "Your account type cannot access this area"));
        }
        String id = claims.getSubject();
        @SuppressWarnings("unchecked") List<String> roles = claims.get("roles", List.class);
        return chain.filter(exchange.mutate().request(r -> r
                .header("X-User-Id", id)
                .header("X-User-Type", userType == null ? "" : userType)
                .header("X-User-Roles", roles == null ? "" : String.join(",", roles))).build());
    }

    @Override
    public int getOrder() { return Ordered.HIGHEST_PRECEDENCE + 10; }
}
