package com.dndprep.shared.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    @Bean
    public OpenAPI dndPrepOpenApi() {
        return new OpenAPI()
            .info(new Info()
                .title("D&D Roleplay Prep API")
                .version("0.1.0")
                .description("Modular monolith API for character roleplay preparation, lore search, and live coaching."))
            .servers(List.of(new Server().url("/").description("Same origin as the web application")))
            .components(new Components()
                .addSecuritySchemes("sessionCookie", new SecurityScheme()
                    .type(SecurityScheme.Type.APIKEY)
                    .in(SecurityScheme.In.COOKIE)
                    .name("DNDPREP_SESSION")));
    }
}
