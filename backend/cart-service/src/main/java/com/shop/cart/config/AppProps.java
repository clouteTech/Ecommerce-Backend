package com.shop.cart.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String catalogUrl, String inventoryUrl, String pricingUrl, String customerUrl,
                       int cartTtlDays, int checkoutTtlMinutes, int maxQtyPerSku, BigDecimal freeShippingThreshold, BigDecimal shippingFeePerSeller, String shippingUrl) {}
