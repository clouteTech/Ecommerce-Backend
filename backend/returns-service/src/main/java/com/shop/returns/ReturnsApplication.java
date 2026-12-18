package com.shop.returns;

import com.shop.returns.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.returns", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class ReturnsApplication {
    public static void main(String[] args) { SpringApplication.run(ReturnsApplication.class, args); }
}