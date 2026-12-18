package com.shop.shipping.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String orderUrl, String sellerUrl, int maxDeliveryAttempts, boolean seedEnabled, String inventoryUrl) {}