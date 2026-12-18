package com.shop.identity.service;

import com.shop.common.web.ApiException;
import com.shop.identity.config.AppProps;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.UUID;

/** Calls the Authorization Service decision API (RBAC + ABAC). Fails closed: if it cannot answer, the action is refused. */
@Component
public class AuthzClient {

    private static final Logger log = LoggerFactory.getLogger(AuthzClient.class);
    private final RestClient http;

    public AuthzClient(AppProps props) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.http = RestClient.builder().baseUrl(props.authzUrl()).requestFactory(factory)
                .defaultHeader("X-Internal-Key", props.internalApiKey()).build();
    }

    public record Check(boolean allowed, String reason, String policy) {}

    public Check check(UUID userId, String userType, String permission, Map<String, Object> context) {
        try {
            return http.post().uri("/api/internal/authz/check")
                    .body(Map.of("userId", userId, "userType", userType, "permission", permission, "context", context))
                    .retrieve().body(Check.class);
        } catch (Exception e) {
            log.error("Authorization service unreachable: {}", e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AUTHZ_UNAVAILABLE", "Authorization service unavailable");
        }
    }
}