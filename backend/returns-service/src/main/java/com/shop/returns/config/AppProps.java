package com.shop.returns.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String orderUrl, String paymentUrl, String inventoryUrl, String sellerUrl, int returnWindowDays) {}