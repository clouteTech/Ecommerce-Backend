package com.shop.search;

import com.shop.search.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {"com.shop.search", "com.shop.common"})
@EnableConfigurationProperties(AppProps.class)
public class SearchApplication {
    public static void main(String[] args) { SpringApplication.run(SearchApplication.class, args); }
}