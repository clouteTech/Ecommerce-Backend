package com.shop.config;

import com.shop.config.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.config", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class ConfigApplication {
    public static void main(String[] args) { SpringApplication.run(ConfigApplication.class, args); }
}
