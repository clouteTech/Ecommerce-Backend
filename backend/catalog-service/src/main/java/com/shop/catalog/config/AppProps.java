package com.shop.catalog.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String sellerUrl, String adminUrl, String pricingUrl, String orderUrl,
                       String minioEndpoint, String minioUser, String minioPassword, String imageBucket, boolean seedEnabled) {}
