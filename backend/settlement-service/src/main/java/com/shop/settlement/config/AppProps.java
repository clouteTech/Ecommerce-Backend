package com.shop.settlement.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String orderUrl, String returnsUrl, String sellerUrl, BigDecimal defaultCommissionPercent, boolean seedEnabled) {}