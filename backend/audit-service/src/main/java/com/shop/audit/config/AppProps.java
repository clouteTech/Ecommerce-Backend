package com.shop.audit.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String identityUrl) {}
