package com.shop.settlement;

import com.shop.settlement.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.settlement", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class SettlementApplication {
    public static void main(String[] args) { SpringApplication.run(SettlementApplication.class, args); }
}