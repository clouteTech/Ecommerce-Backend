package com.shop.common.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Shared OpenAPI definition for every service: title from spring.application.name and a JWT Bearer scheme,
 * so Swagger UI shows the "Authorize" button. Active only where springdoc is on the classpath.
 */
@Configuration
@ConditionalOnClass(name = "io.swagger.v3.oas.models.OpenAPI")
public class OpenApiConfig {

    static final String SCHEME = "bearerAuth";

    @Bean
    OpenAPI shopOpenApi(@Value("${spring.application.name:service}") String name) {
        return new OpenAPI()
                // relative server: calls go to the host that served Swagger UI (gateway or service), so no cross-origin/CORS failure
                .addServersItem(new Server().url("/"))
                .info(new Info().title(name).version("1.0.0")
                        .description("Paste the access token from POST /api/auth/login (no 'Bearer ' prefix). "
                                + "/api/internal/** endpoints use the X-Internal-Key header and are not routed by the gateway."))
                .components(new Components().addSecuritySchemes(SCHEME,
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(SCHEME));
    }
}
