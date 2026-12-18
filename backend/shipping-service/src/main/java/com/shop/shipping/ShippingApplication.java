package com.shop.shipping;

import com.shop.shipping.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.shipping", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class ShippingApplication {
    public static void main(String[] args) { SpringApplication.run(ShippingApplication.class, args); }
}