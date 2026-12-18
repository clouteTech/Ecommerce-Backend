package com.shop.notification.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String identityUrl, String customerUrl, String sellerUrl, String orderUrl, String mailFrom, String appBaseUrl) {}