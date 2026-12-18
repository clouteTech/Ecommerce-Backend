package com.shop.support;

import com.shop.support.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.support", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class SupportApplication {
    public static void main(String[] args) { SpringApplication.run(SupportApplication.class, args); }
}
