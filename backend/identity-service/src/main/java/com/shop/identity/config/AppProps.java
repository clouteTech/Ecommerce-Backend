package com.shop.identity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(
        String jwtSecret,
        long accessTtlSeconds,
        int refreshTtlDays,
        String dataEncryptionKey,
        boolean cookieSecure,
        int loginMaxAttempts,
        int lockMinutes,
        int otpTtlMinutes,
        String mailFrom,
        Seed seed,
        String authzUrl,
        String internalApiKey) {

    public record Seed(String password, String totpSecret) {}
}
