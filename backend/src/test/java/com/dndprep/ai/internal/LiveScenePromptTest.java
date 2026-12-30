package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LiveScenePromptTest {

    private static final String SECTION_PREFIX = "### Инструкция режима\n";
    private static final int MAX_PROMPT_CHARS = 1170;
    private static final int MAX_SECTION_CHARS = 1200;

    @Test
    void registersLiveScenePromptWithinContextAssemblerBudget() {
        PromptRegistry registry = new PromptRegistry();

        assertThat(registry.version(PromptRegistry.LIVE_SCENE)).isEqualTo("live_scene_v1");
        String text = registry.text(PromptRegistry.LIVE_SCENE);
        assertThat(text).contains("live_scene_v1");
        assertThat(text).contains("lookup_lore");
        assertThat(text.length()).isLessThanOrEqualTo(MAX_PROMPT_CHARS);
        assertThat((SECTION_PREFIX + text).length()).isLessThanOrEqualTo(MAX_SECTION_CHARS);
        assertThat(registry.text(PromptRegistry.LIVE_SCENE_V1)).isEqualTo(text);
    }
}
