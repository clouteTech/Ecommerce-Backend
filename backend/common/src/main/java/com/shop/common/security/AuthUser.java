package com.shop.common.security;

import java.util.List;
import java.util.UUID;

/** The authenticated caller. Services must take identity from here, never from request bodies. */
public record AuthUser(UUID userId, String userType, List<String> roles) {
}
