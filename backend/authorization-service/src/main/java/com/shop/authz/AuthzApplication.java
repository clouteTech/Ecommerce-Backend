package com.shop.authz;

import com.shop.authz.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.authz", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class AuthzApplication {
    public static void main(String[] args) { SpringApplication.run(AuthzApplication.class, args); }
}