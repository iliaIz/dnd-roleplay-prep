package com.dndprep.shared.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MapSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.math.BigDecimal;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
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
                .addParameters("CsrfToken", new HeaderParameter()
                    .name("X-XSRF-TOKEN").required(true).schema(new StringSchema())
                    .description("Must equal the XSRF-TOKEN cookie value"))
                .addResponses("Unauthorized", problem("Not authenticated"))
                .addResponses("Forbidden", problem("CSRF token missing or invalid"))
                .addResponses("NotFound", problem("Resource not found or owned by another user"))
                .addResponses("ValidationError", problem("Request validation failed"))
                .addResponses("PreconditionFailed", problem("Version mismatch. currentVersion carries the stored version"))
                .addResponses("TooManyRequests", problem("Rate limit exceeded")
                    .addHeaderObject("Retry-After", new Header().schema(new IntegerSchema())))
                .addResponses("BadGateway", problem("AI provider error or invalid structured response"))
                .addResponses("ServiceUnavailable", problem("AI is not configured or unavailable"))
                .addSecuritySchemes("sessionCookie", new SecurityScheme()
                    .type(SecurityScheme.Type.APIKEY)
                    .in(SecurityScheme.In.COOKIE)
                    .name("DNDPREP_SESSION")));
    }

    private static ApiResponse problem(String description) {
        return new ApiResponse().description(description).content(new Content()
            .addMediaType("application/problem+json", new MediaType()
                .schema(new Schema<>().$ref("#/components/schemas/ProblemDetail"))));
    }

    @Bean
    OpenApiCustomizer loreSearchExclusiveMinimum() {
        return api -> {
            Schema<?> item = api.getComponents().getSchemas().get("LoreSearchItem");
            if (item == null || item.getProperties() == null) {
                return;
            }
            Schema<?> score = (Schema<?>) item.getProperties().get("score");
            if (score != null) {
                // OpenAPI 3.1 expresses exclusive bounds numerically; swagger-core ignores the 3.0 boolean flag.
                score.setMinimum(null);
                score.setExclusiveMinimumValue(BigDecimal.ZERO);
            }
        };
    }

    @Bean
    OpenApiCustomizer problemDetailExtensions() {
        return api -> {
            Schema<?> schema = api.getComponents().getSchemas().get("ProblemDetail");
            // Spring serializes extension properties directly on the problem object.
            schema.getProperties().remove("properties");
            schema.required(List.of("title", "status"))
                .addProperty("traceId", new StringSchema())
                .addProperty("errors", new MapSchema().additionalProperties(new StringSchema()))
                .addProperty("currentVersion", new IntegerSchema().minimum(BigDecimal.ONE));
        };
    }
}
