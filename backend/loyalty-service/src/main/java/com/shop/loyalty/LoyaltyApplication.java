package com.shop.loyalty;

import com.shop.loyalty.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.loyalty", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class LoyaltyApplication {
    public static void main(String[] args) { SpringApplication.run(LoyaltyApplication.class, args); }
}
