package com.shop.guest;

import com.shop.guest.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.guest", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class GuestApplication {
    public static void main(String[] args) { SpringApplication.run(GuestApplication.class, args); }
}
