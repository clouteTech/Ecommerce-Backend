package com.shop.shipping.config;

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
    @Bean(name = "orderClient") InternalClient orderClient(AppProps p) { return new InternalClient("Order service", p.orderUrl(), p.internalApiKey()); }
    @Bean(name = "sellerClient") InternalClient sellerClient(AppProps p) { return new InternalClient("Seller service", p.sellerUrl(), p.internalApiKey()); }
    @Bean(name = "inventoryClient") InternalClient inventoryClient(AppProps p) { return new InternalClient("Inventory service", p.inventoryUrl(), p.internalApiKey()); }
    @Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean java.time.Clock clock() { return java.time.Clock.systemUTC(); }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, JwtService jwt, AppProps props) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/api/internal/**").hasRole("INTERNAL")
                .requestMatchers("/api/customer/**").hasRole("CUSTOMER")
                .requestMatchers("/api/seller/**").hasRole("SELLER")
                .requestMatchers("/api/admin/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/track/**").permitAll()
                // delivery estimation is open to guests (read-only, reserves nothing); order delivery endpoints need a signed-in user
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/shipping/serviceability", "/api/shipping/estimate", "/api/shipping/products/*/delivery-estimate").permitAll()
                .requestMatchers("/api/shipping/orders/**").authenticated()
                .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .anyRequest().authenticated())
            .addFilterBefore(new InternalKeyFilter(props.internalApiKey()), UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new JwtAuthFilter(jwt), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}