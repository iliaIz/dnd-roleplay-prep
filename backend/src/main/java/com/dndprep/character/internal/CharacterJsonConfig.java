package com.dndprep.character.internal;

import static tools.jackson.databind.cfg.CoercionAction.Fail;
import static tools.jackson.databind.cfg.CoercionInputShape.Boolean;
import static tools.jackson.databind.cfg.CoercionInputShape.Float;
import static tools.jackson.databind.cfg.CoercionInputShape.Integer;

import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.type.LogicalType;

@Configuration(proxyBeanMethods = false)
class CharacterJsonConfig implements WebMvcConfigurer {

    @Bean
    OpenApiCustomizer characterSchemas() {
        return api -> {
            var schemas = api.getComponents().getSchemas();
            Schema<?> create = schemas.get("CharacterCreateRequest");
            create.getProperties().get("archetype").setDefault("");
            schemas.put("StringList", new ArraySchema().maxItems(StringLists.MAX_ITEMS)
                .items(new StringSchema().maxLength(StringLists.MAX_LENGTH)));
            configureBlock(schemas.get("CoreIdentity"), "principles", "fears", "antiPatterns");
            configureBlock(schemas.get("VoiceProfile"), "favoritePhrases", "verbalTics", "physicalHabits");
            configureBlock(schemas.get("SessionState"), "activeHooks");
        };
    }

    private static void configureBlock(Schema<?> block, String... lists) {
        block.addProperty("schemaVersion", new IntegerSchema()._enum(List.of(1)));
        for (String property : lists) {
            block.addProperty(property, new Schema<>().$ref("#/components/schemas/StringList"));
        }
    }

    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        builder.configureMessageConverters(converter -> {
            if (converter instanceof JacksonJsonHttpMessageConverter json) {
                // Enforce the closed request schemas without changing other modules' JSON handling.
                var strict = json.getMapper().rebuild()
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .withCoercionConfig(LogicalType.Textual, config -> config
                        .setCoercion(Integer, Fail).setCoercion(Float, Fail).setCoercion(Boolean, Fail))
                    .build();
                json.registerMappersForType(CharacterCreateRequest.class, m -> m.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(CharacterUpdateRequest.class, m -> m.put(MediaType.APPLICATION_JSON, strict));
            }
        });
    }
}
