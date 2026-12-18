package com.shop.seller.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String dataEncryptionKey, String identityUrl, String authzUrl, String adminUrl,
                       String minioEndpoint, String minioUser, String minioPassword, String kycBucket, boolean seedEnabled) {}