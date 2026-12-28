package com.dndprep.campaign.internal;

import static tools.jackson.databind.cfg.CoercionAction.Fail;
import static tools.jackson.databind.cfg.CoercionInputShape.Boolean;
import static tools.jackson.databind.cfg.CoercionInputShape.Float;
import static tools.jackson.databind.cfg.CoercionInputShape.Integer;

import com.dndprep.campaign.WorldLaws;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.util.List;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.type.LogicalType;

@Configuration(proxyBeanMethods = false)
class CampaignJsonConfig implements WebMvcConfigurer {

    @Bean
    OpenApiCustomizer campaignSchemaDefaults() {
        return api -> {
            // String-valued annotations cannot express the numeric enum or these JSON defaults.
            var schemas = api.getComponents().getSchemas();
            Schema<?> laws = schemas.get("WorldLaws");
            laws.addProperty("schemaVersion", new IntegerSchema()._enum(List.of(1)));
            Schema<?> create = schemas.get("CampaignCreateRequest");
            create.getProperties().get("tone").setDefault("");
            create.addProperty("worldLaws", new Schema<WorldLaws>()
                ._default(WorldLaws.EMPTY)
                .addAllOfItem(new Schema<>().$ref("#/components/schemas/WorldLaws")));
            Schema<?> lore = schemas.get("LoreEntryCreateRequest");
            lore.getProperties().get("content").setDefault("");
            lore.getProperties().get("tags").setDefault(List.of());

            // In Java null represents an omitted filter. Explicit null is not a wire value.
            var listLore = api.getPaths().get("/api/v1/campaigns/{campaignId}/lore").getGet();
            for (var parameter : listLore.getParameters()) {
                Schema<?> filter = parameter.getSchema();
                if ("tag".equals(parameter.getName())) {
                    filter.setTypes(Set.of("string"));
                } else if ("pinned".equals(parameter.getName())) {
                    filter.setTypes(Set.of("boolean"));
                }
            }
        };
    }

    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        builder.configureMessageConverters(converter -> {
            if (converter instanceof JacksonJsonHttpMessageConverter json) {
                // Enforce the closed request schemas without changing other modules' JSON handling.
                var strict = json.getMapper().rebuild()
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .withCoercionConfig(LogicalType.Textual, config -> config
                        .setCoercion(Integer, Fail).setCoercion(Float, Fail).setCoercion(Boolean, Fail))
                    .build();
                json.registerMappersForType(CampaignCreateRequest.class, m -> m.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(CampaignUpdateRequest.class, m -> m.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(LoreEntryCreateRequest.class, m -> m.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(LoreEntryUpdateRequest.class, m -> m.put(MediaType.APPLICATION_JSON, strict));
            }
        });
    }
}
