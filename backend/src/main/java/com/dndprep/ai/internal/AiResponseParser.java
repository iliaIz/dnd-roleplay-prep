package com.dndprep.ai.internal;

import com.dndprep.prep.CoachFeedback;
import com.dndprep.prep.InCharacterHit;
import com.dndprep.prep.NewChallenge;
import com.dndprep.prep.OutOfCharacterBreak;
import com.dndprep.prep.SuggestedStateUpdates;
import com.dndprep.prep.TranscriptTurn;
import com.dndprep.prep.TranscriptTurnRole;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Strictly parses and validates Gemini structured output for Stage 3 operations. */
@Component
class AiResponseParser {

    static final int MAX_HITS = 20;
    static final int MAX_BREAKS = 20;
    static final int MIN_CHALLENGES = 1;
    static final int MAX_NEW_CHALLENGES = 5;
    static final int MIN_GENERATED_CHALLENGES = 3;
    static final int MAX_GENERATED_CHALLENGES = 5;
    private static final int MAX_BLITZ_ANCHORS = 10;

    private final JsonMapper jsonMapper;

    AiResponseParser(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    BlitzOutput parseBlitz(String text) {
        JsonNode root = parseObject(text, "blitz");
        requireFields(root, "blitz", "reply", "complete", "anchors");
        String reply = requiredText(root, "reply", "blitz");
        JsonNode completeNode = root.required("complete");
        if (!completeNode.isBoolean()) {
            throw invalid("blitz.complete must be a boolean");
        }
        List<String> anchors = textArray(root.required("anchors"), "blitz.anchors");
        if (anchors.size() > MAX_BLITZ_ANCHORS) {
            throw invalid("blitz.anchors must contain at most " + MAX_BLITZ_ANCHORS + " items");
        }
        return new BlitzOutput(reply, completeNode.asBoolean(), anchors);
    }

    List<NewChallenge> parseChallenges(String text) {
        JsonNode root = parseObject(text, "challenges");
        requireFields(root, "challenges", "challenges");
        List<NewChallenge> challenges = challengeArray(
            root.required("challenges"),
            "challenges.challenges",
            MIN_GENERATED_CHALLENGES,
            MAX_GENERATED_CHALLENGES
        );
        return challenges;
    }

    CoachFeedback parseDirector(String text, List<TranscriptTurn> transcriptTurns) {
        JsonNode root = parseObject(text, "director");
        requireFields(root, "director",
            "inCharacterHits", "outOfCharacterBreaks", "suggestedStateUpdates", "newChallenges");

        JsonNode hitsNode = root.required("inCharacterHits");
        if (!hitsNode.isArray() || hitsNode.size() > MAX_HITS) {
            throw invalid("director.inCharacterHits must be an array of at most " + MAX_HITS + " items");
        }
        List<InCharacterHit> hits = new ArrayList<>(hitsNode.size());
        for (int i = 0; i < hitsNode.size(); i++) {
            JsonNode hit = objectAt(hitsNode, i, "director.inCharacterHits[" + i + "]");
            requireFields(hit, "director.inCharacterHits[" + i + "]", "quote", "trait", "explanation");
            hits.add(new InCharacterHit(
                quote(hit, "director.inCharacterHits[" + i + "].quote", transcriptTurns),
                requiredText(hit, "trait", "director.inCharacterHits[" + i + "]"),
                requiredText(hit, "explanation", "director.inCharacterHits[" + i + "]")
            ));
        }

        JsonNode breaksNode = root.required("outOfCharacterBreaks");
        if (!breaksNode.isArray() || breaksNode.size() > MAX_BREAKS) {
            throw invalid("director.outOfCharacterBreaks must be an array of at most " + MAX_BREAKS + " items");
        }
        List<OutOfCharacterBreak> breaks = new ArrayList<>(breaksNode.size());
        for (int i = 0; i < breaksNode.size(); i++) {
            String path = "director.outOfCharacterBreaks[" + i + "]";
            JsonNode item = objectAt(breaksNode, i, path);
            requireFields(item, path, "quote", "violatedRule", "alternativeLine", "explanation");
            breaks.add(new OutOfCharacterBreak(
                quote(item, path + ".quote", transcriptTurns),
                requiredText(item, "violatedRule", path),
                requiredText(item, "alternativeLine", path),
                requiredText(item, "explanation", path)
            ));
        }

        JsonNode stateNode = root.required("suggestedStateUpdates");
        if (!stateNode.isObject()) {
            throw invalid("director.suggestedStateUpdates must be an object");
        }
        requireFields(stateNode, "director.suggestedStateUpdates", "emotionalTone", "activeHooks");
        String emotionalTone = textValue(stateNode.required("emotionalTone"),
            "director.suggestedStateUpdates.emotionalTone").strip();
        List<String> activeHooks = textArray(
            stateNode.required("activeHooks"), "director.suggestedStateUpdates.activeHooks");

        List<NewChallenge> newChallenges = challengeArray(
            root.required("newChallenges"),
            "director.newChallenges",
            MIN_CHALLENGES,
            MAX_NEW_CHALLENGES
        );

        return new CoachFeedback(
            1,
            List.copyOf(hits),
            List.copyOf(breaks),
            new SuggestedStateUpdates(emotionalTone, activeHooks),
            newChallenges
        );
    }

    private JsonNode parseObject(String text, String operation) {
        if (text == null || text.isBlank()) {
            throw invalid(operation + " response is empty");
        }
        try {
            JsonNode root = jsonMapper.readTree(text);
            if (root == null || !root.isObject()) {
                throw invalid(operation + " response must be a JSON object");
            }
            return root;
        } catch (AiResponseException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new AiResponseException(operation + " response is not valid JSON");
        }
    }

    private static List<NewChallenge> challengeArray(JsonNode array, String path, int minItems, int maxItems) {
        if (!array.isArray()) {
            throw invalid(path + " must be an array");
        }
        if (array.size() < minItems || array.size() > maxItems) {
            throw invalid(path + " must contain " + minItems + ".." + maxItems + " items");
        }
        List<NewChallenge> challenges = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            String itemPath = path + "[" + i + "]";
            JsonNode item = objectAt(array, i, itemPath);
            requireFields(item, itemPath, "title", "triggerCue");
            challenges.add(new NewChallenge(
                requiredText(item, "title", itemPath),
                requiredText(item, "triggerCue", itemPath)
            ));
        }
        return List.copyOf(challenges);
    }

    private static JsonNode objectAt(JsonNode array, int index, String path) {
        JsonNode item = array.get(index);
        if (item == null || !item.isObject()) {
            throw invalid(path + " must be an object");
        }
        return item;
    }

    private static void requireFields(JsonNode object, String path, String... fields) {
        Set<String> allowed = new LinkedHashSet<>(List.of(fields));
        var names = object.propertyNames();
        for (String name : names) {
            if (!allowed.contains(name)) {
                throw invalid(path + " contains unexpected field: " + name);
            }
            if (!object.has(name)) {
                throw invalid(path + " is missing field: " + name);
            }
        }
        for (String field : fields) {
            if (!object.has(field) || object.required(field).isNull()) {
                throw invalid(path + " is missing field: " + field);
            }
        }
    }

    private static String requiredText(JsonNode object, String field, String path) {
        String value = textValue(object.required(field), path + "." + field).strip();
        if (value.isEmpty()) {
            throw invalid(path + "." + field + " must not be blank");
        }
        return value;
    }

    private static String textValue(JsonNode node, String path) {
        if (!node.isString()) {
            throw invalid(path + " must be a string");
        }
        return node.asString();
    }

    private static List<String> textArray(JsonNode node, String path) {
        if (!node.isArray()) {
            throw invalid(path + " must be an array");
        }
        List<String> values = new ArrayList<>(node.size());
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            String itemPath = path + "[" + i + "]";
            if (item == null || !item.isString()) {
                throw invalid(itemPath + " must be a string");
            }
            values.add(item.asString().strip());
        }
        return List.copyOf(values);
    }

    private static String quote(JsonNode object, String path, List<TranscriptTurn> transcriptTurns) {
        String quote = requiredText(object, "quote", path.substring(0, path.lastIndexOf('.')));
        boolean found = transcriptTurns.stream()
            .filter(turn -> turn.role() == TranscriptTurnRole.PLAYER)
            .anyMatch(turn -> turn.content().strip().contains(quote));
        if (!found) {
            throw invalid(path + " is not an exact substring of a PLAYER turn");
        }
        return quote;
    }

    private static AiResponseException invalid(String message) {
        return new AiResponseException(message);
    }

    record BlitzOutput(String reply, boolean complete, List<String> anchors) {}
}
