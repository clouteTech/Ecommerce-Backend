package com.shop.seller;

import com.shop.seller.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.seller", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class SellerApplication {
    public static void main(String[] args) { SpringApplication.run(SellerApplication.class, args); }
}