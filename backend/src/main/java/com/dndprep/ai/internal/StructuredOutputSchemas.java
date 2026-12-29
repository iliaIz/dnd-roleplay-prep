package com.dndprep.ai.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON Schemas passed to Gemini as responseJsonSchema for strict structured output. */
public final class StructuredOutputSchemas {

    private StructuredOutputSchemas() {}

    public static Map<String, Object> blitz() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("reply", string(1));
        properties.put("complete", Map.of("type", "boolean"));
        properties.put("anchors", stringArray(0, 10));
        return object(properties, List.of("reply", "complete", "anchors"));
    }

    public static Map<String, Object> challenges() {
        Map<String, Object> item = object(map(
            "title", string(1),
            "triggerCue", string(1)
        ), List.of("title", "triggerCue"));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("challenges", array(item, 3, 5));
        return object(properties, List.of("challenges"));
    }

    public static Map<String, Object> postSceneDirector() {
        Map<String, Object> hit = object(map(
            "quote", string(1),
            "trait", string(1),
            "explanation", string(1)
        ), List.of("quote", "trait", "explanation"));
        Map<String, Object> breakItem = object(map(
            "quote", string(1),
            "violatedRule", string(1),
            "alternativeLine", string(1),
            "explanation", string(1)
        ), List.of("quote", "violatedRule", "alternativeLine", "explanation"));
        Map<String, Object> stateUpdates = object(map(
            "emotionalTone", string(0),
            "activeHooks", stringArray(0, 20)
        ), List.of("emotionalTone", "activeHooks"));
        Map<String, Object> newChallenge = object(map(
            "title", string(1),
            "triggerCue", string(1)
        ), List.of("title", "triggerCue"));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("inCharacterHits", array(hit, 0, 20));
        properties.put("outOfCharacterBreaks", array(breakItem, 0, 20));
        properties.put("suggestedStateUpdates", stateUpdates);
        properties.put("newChallenges", array(newChallenge, 1, 5));
        return object(properties, List.of(
            "inCharacterHits", "outOfCharacterBreaks", "suggestedStateUpdates", "newChallenges"
        ));
    }

    private static Map<String, Object> object(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    private static Map<String, Object> string(int minLength) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "string");
        if (minLength > 0) {
            schema.put("minLength", minLength);
        }
        return schema;
    }

    private static Map<String, Object> stringArray(int minItems, int maxItems) {
        return array(string(0), minItems, maxItems);
    }

    private static Map<String, Object> array(Map<String, Object> items, int minItems, int maxItems) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "array");
        schema.put("items", items);
        schema.put("minItems", minItems);
        schema.put("maxItems", maxItems);
        return schema;
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }
}
