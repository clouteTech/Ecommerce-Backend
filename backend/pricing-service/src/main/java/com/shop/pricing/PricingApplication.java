package com.shop.pricing;

import com.shop.pricing.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.pricing", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class PricingApplication {
    public static void main(String[] args) { SpringApplication.run(PricingApplication.class, args); }
}
