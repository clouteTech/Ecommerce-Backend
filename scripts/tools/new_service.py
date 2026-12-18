"""Scaffolds a Spring Boot microservice in the same shape as the existing ones (JWT + internal-key security, Flyway, outbox, health).
Usage: python scripts/tools/new_service.py <name> <package> <port> <database> "<extra security rules>"
Run once per service; it never overwrites an existing module."""
import os, sys
name, pkg, port, db, rules = sys.argv[1:6]
root = os.path.join('backend', name)
if os.path.exists(root): sys.exit(name + ' already exists')
cls = ''.join(w.capitalize() for w in name.replace('-service', '').split('-'))
base = os.path.join(root, 'src', 'main'); jdir = os.path.join(base, 'java', 'com', 'shop', pkg)
for d in ('api', 'config', 'service', 'domain'): os.makedirs(os.path.join(jdir, d))
os.makedirs(os.path.join(base, 'resources', 'db', 'migration'))
tpl = open('backend/guest-service/pom.xml', encoding='utf8').read().replace('guest-service', name).replace('<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-data-redis</artifactId></dependency>\n', '')
open(os.path.join(root, 'pom.xml'), 'w', encoding='utf8', newline='').write(tpl)
open(os.path.join(base, 'resources', 'application.yml'), 'w', encoding='utf8', newline='').write(f'''server:
  port: ${{SERVER_PORT:{port}}}

spring:
  application:
    name: {name}
  datasource:
    url: jdbc:postgresql://${{POSTGRES_HOST:localhost}}:${{POSTGRES_PORT:5432}}/{db}
    username: ${{POSTGRES_USER:postgres}}
    password: ${{POSTGRES_PASSWORD}}
    hikari:
      maximum-pool-size: ${{DB_POOL_MAX:4}}
      minimum-idle: 1
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: validate
  flyway:
    enabled: true
  servlet:
    multipart:
      max-file-size: 5MB
      max-request-size: 6MB

app:
  jwt-secret: ${{JWT_SECRET}}
  access-ttl-seconds: 900
  internal-api-key: ${{INTERNAL_API_KEY}}
  authz-url: ${{AUTHZ_URL:http://localhost:8102}}
  order-url: ${{ORDER_URL:http://localhost:8110}}
  pricing-url: ${{PRICING_URL:http://localhost:8119}}
  customer-url: ${{CUSTOMER_URL:http://localhost:8108}}

management:
  endpoints:
    web:
      exposure:
        include: health,info
  health:
    redis:
      enabled: false
''')
open(os.path.join(jdir, cls + 'Application.java'), 'w', encoding='utf8', newline='').write(f'''package com.shop.{pkg};

import com.shop.{pkg}.config.AppProps;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = {{"com.shop.{pkg}", "com.shop.common"}})
@EnableConfigurationProperties(AppProps.class)
public class {cls}Application {{
    public static void main(String[] args) {{ SpringApplication.run({cls}Application.class, args); }}
}}
''')
open(os.path.join(jdir, 'config', 'AppProps.java'), 'w', encoding='utf8', newline='').write(f'''package com.shop.{pkg}.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProps(String jwtSecret, long accessTtlSeconds, String internalApiKey, String authzUrl, String orderUrl, String pricingUrl, String customerUrl) {{}}
''')
open(os.path.join(jdir, 'config', 'Config.java'), 'w', encoding='utf8', newline='').write(f'''package com.shop.{pkg}.config;

import com.shop.common.client.InternalClient;
import com.shop.common.security.InternalKeyFilter;
import com.shop.common.security.JwtAuthFilter;
import com.shop.common.security.JwtService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class Config {{
    @Bean JwtService jwtService(AppProps p) {{ return new JwtService(p.jwtSecret(), p.accessTtlSeconds()); }}
    @Bean(name = "authzClient") InternalClient authzClient(AppProps p) {{ return new InternalClient("Authorization service", p.authzUrl(), p.internalApiKey()); }}
    @Bean(name = "orderClient") InternalClient orderClient(AppProps p) {{ return new InternalClient("Order service", p.orderUrl(), p.internalApiKey()); }}
    @Bean(name = "pricingClient") InternalClient pricingClient(AppProps p) {{ return new InternalClient("Pricing service", p.pricingUrl(), p.internalApiKey()); }}
    @Bean(name = "customerClient") InternalClient customerClient(AppProps p) {{ return new InternalClient("Customer service", p.customerUrl(), p.internalApiKey()); }}

    @Bean
    SecurityFilterChain chain(HttpSecurity http, JwtService jwt, AppProps props) throws Exception {{
        http.csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .authorizeHttpRequests(a -> a
{rules}
                .requestMatchers("/api/internal/**").hasRole("INTERNAL")
                .requestMatchers("/api/admin/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .anyRequest().authenticated())
            .addFilterBefore(new InternalKeyFilter(props.internalApiKey()), UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new JwtAuthFilter(jwt), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }}
}}
''')
open(os.path.join(base, 'resources', 'db', 'migration', 'V1__schema.sql'), 'w', encoding='utf8', newline='').write('''-- placeholder replaced by the module's own schema (see below)
''')
print('created', root)
