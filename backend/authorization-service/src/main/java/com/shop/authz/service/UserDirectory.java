package com.shop.authz.service;

import com.shop.authz.config.AppProps;
import com.shop.common.client.InternalClient;
import com.shop.common.web.ApiException;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Account state from identity-service (no cross-database access). Fails closed: unreachable means no assignment. */
@Component
public class UserDirectory {

    record UserState(UUID userId, String userType, String status) {}

    private final InternalClient identity;

    public UserDirectory(AppProps props) {
        this.identity = new InternalClient("identity-service", props.identityUrl(), props.internalApiKey());
    }

    public void requireActive(UUID userId) {
        UserState s = identity.get("/api/internal/identity/users/" + userId + "/state", UserState.class);
        if (s == null || !"ACTIVE".equals(s.status())) throw ApiException.conflict("USER_INACTIVE", "Roles can only be assigned to active accounts");
    }
}
