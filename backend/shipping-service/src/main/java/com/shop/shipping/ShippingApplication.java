package com.shop.shipping;

import com.shop.shipping.config.AppProps;
import com.shop.shipping.delivery.config.DeliveryProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.shipping", "com.shop.common"})
@EnableConfigurationProperties({AppProps.class, DeliveryProperties.class})
public class ShippingApplication {
    public static void main(String[] args) { SpringApplication.run(ShippingApplication.class, args); }
}