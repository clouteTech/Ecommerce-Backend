package com.shop.admin.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String identityUrl, String authzUrl,
                       String appBaseUrl, int invitationTtlHours, String mailFrom) {}