package com.shop.seller.config;

import com.shop.common.client.InternalClient;
import com.shop.common.crypto.AesGcm;
import com.shop.common.security.InternalKeyFilter;
import com.shop.common.security.JwtAuthFilter;
import com.shop.common.security.JwtService;
import io.minio.MinioClient;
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
public class SecurityConfig {
    @Bean JwtService jwtService(AppProps p) { return new JwtService(p.jwtSecret(), p.accessTtlSeconds()); }
    @Bean AesGcm aesGcm(AppProps p) { return new AesGcm(p.dataEncryptionKey()); }
    @Bean MinioClient minio(AppProps p) { return MinioClient.builder().endpoint(p.minioEndpoint()).credentials(p.minioUser(), p.minioPassword()).build(); }
    @Bean(name = "authzClient") InternalClient authzClient(AppProps p) { return new InternalClient("Authorization service", p.authzUrl(), p.internalApiKey()); }
    @Bean(name = "identityClient") InternalClient identityClient(AppProps p) { return new InternalClient("Identity service", p.identityUrl(), p.internalApiKey()); }
    @Bean(name = "adminClient") InternalClient adminClient(AppProps p) { return new InternalClient("Admin service", p.adminUrl(), p.internalApiKey()); }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, JwtService jwt, AppProps props) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/api/internal/**").hasRole("INTERNAL")
                .requestMatchers("/api/seller/**").hasRole("SELLER")
                .requestMatchers("/api/admin/sellers/**", "/api/admin/sellers").hasAnyRole("ADMIN", "SUPER_ADMIN")
                .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .anyRequest().authenticated())
            .addFilterBefore(new InternalKeyFilter(props.internalApiKey()), UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new JwtAuthFilter(jwt), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}