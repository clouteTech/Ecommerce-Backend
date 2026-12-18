package com.shop.cart.config;

import com.shop.common.client.InternalClient;
import com.shop.common.security.InternalKeyFilter;
import com.shop.common.security.JwtAuthFilter;
import com.shop.common.security.JwtService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class Config {
    @Bean JwtService jwtService(AppProps p) { return new JwtService(p.jwtSecret(), p.accessTtlSeconds()); }
    @Bean(name = "authzClient") InternalClient authzClient(AppProps p) { return new InternalClient("Authorization service", p.authzUrl(), p.internalApiKey()); }
    @Bean(name = "catalogClient") InternalClient catalogClient(AppProps p) { return new InternalClient("Catalogue service", p.catalogUrl(), p.internalApiKey()); }
    @Bean(name = "inventoryClient") InternalClient inventoryClient(AppProps p) { return new InternalClient("Inventory service", p.inventoryUrl(), p.internalApiKey()); }
    @Bean(name = "pricingClient") InternalClient pricingClient(AppProps p) { return new InternalClient("Pricing service", p.pricingUrl(), p.internalApiKey()); }
    @Bean(name = "shippingClient") InternalClient shippingClient(AppProps p) { return new InternalClient("Shipping service", p.shippingUrl(), p.internalApiKey()); }
    @Bean(name = "customerClient") InternalClient customerClient(AppProps p) { return new InternalClient("Customer service", p.customerUrl(), p.internalApiKey()); }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, JwtService jwt, AppProps props) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/api/internal/**").hasRole("INTERNAL")
                .requestMatchers("/api/customer/**").hasRole("CUSTOMER")
                .requestMatchers("/api/guest/cart/**", "/api/guest/cart").permitAll()   // signed-out visitors; the guest session is checked in GuestCartService
                .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .anyRequest().authenticated())
            .addFilterBefore(new InternalKeyFilter(props.internalApiKey()), UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new JwtAuthFilter(jwt), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
