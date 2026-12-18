package com.shop.inventory.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String sellerUrl, String catalogUrl, int defaultReservationMinutes, boolean seedEnabled, String shippingUrl) {}
