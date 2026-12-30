package com.dndprep.ai.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Versioned prompt artifacts loaded fail-fast from the classpath. */
@Component
public class PromptRegistry {

    public static final String BLITZ = "blitz";
    public static final String CHALLENGES = "challenges";
    public static final String POST_SCENE_DIRECTOR = "post_scene_director";
    public static final String LIVE_SCENE = "live_scene";
    public static final String COACH_PAUSE = "coach_pause";

    public static final String BLITZ_V1 = "blitz_v1";
    public static final String CHALLENGES_V1 = "challenges_v1";
    public static final String POST_SCENE_DIRECTOR_V1 = "post_scene_director_v1";
    public static final String LIVE_SCENE_V1 = "live_scene_v1";
    public static final String COACH_PAUSE_V1 = "coach_pause_v1";

    private final Map<String, PromptArtifact> artifacts;

    public PromptRegistry() {
        Map<String, PromptArtifact> loaded = new LinkedHashMap<>();
        register(loaded, BLITZ, BLITZ_V1);
        register(loaded, CHALLENGES, CHALLENGES_V1);
        register(loaded, POST_SCENE_DIRECTOR, POST_SCENE_DIRECTOR_V1);
        register(loaded, LIVE_SCENE, LIVE_SCENE_V1);
        register(loaded, COACH_PAUSE, COACH_PAUSE_V1);
        this.artifacts = Map.copyOf(loaded);
    }

    public PromptArtifact get(String artifactIdOrVersion) {
        PromptArtifact artifact = artifacts.get(artifactIdOrVersion);
        if (artifact == null) {
            throw new IllegalArgumentException("Unknown prompt artifact: " + artifactIdOrVersion);
        }
        return artifact;
    }

    public String text(String artifactIdOrVersion) {
        return get(artifactIdOrVersion).text();
    }

    public String version(String artifactId) {
        return get(artifactId).version();
    }

    private static void register(Map<String, PromptArtifact> loaded, String artifactId, String version) {
        String path = "ai/prompts/" + version + ".md";
        var resource = new ClassPathResource(path);
        if (!resource.exists()) {
            throw new IllegalStateException("Missing prompt artifact: " + path);
        }
        try (var input = resource.getInputStream()) {
            String text = new String(input.readAllBytes(), StandardCharsets.UTF_8).strip();
            if (text.isEmpty()) {
                throw new IllegalStateException("Empty prompt artifact: " + path);
            }
            PromptArtifact artifact = new PromptArtifact(artifactId, version, text);
            loaded.put(artifactId, artifact);
            loaded.put(version, artifact);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read prompt artifact: " + path, ex);
        }
    }

    public record PromptArtifact(String artifactId, String version, String text) {}
}
