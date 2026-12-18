package com.shop.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String cartUrl, String inventoryUrl, String pricingUrl, String paymentUrl, String sellerUrl,
                       BigDecimal taxRatePercent, int unpaidOrderMinutes) {}
