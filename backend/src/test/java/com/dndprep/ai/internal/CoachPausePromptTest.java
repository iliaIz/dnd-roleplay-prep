package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CoachPausePromptTest {

    private static final String SECTION_PREFIX = "### Инструкция режима\n";
    private static final int MAX_PROMPT_CHARS = 1170;
    private static final int MAX_SECTION_CHARS = 1200;

    @Test
    void registersCoachPausePromptWithinContextAssemblerBudget() {
        PromptRegistry registry = new PromptRegistry();

        assertThat(registry.version(PromptRegistry.COACH_PAUSE)).isEqualTo("coach_pause_v1");
        String text = registry.text(PromptRegistry.COACH_PAUSE);
        assertThat(text).contains("coach_pause_v1");
        assertThat(text.length()).isLessThanOrEqualTo(MAX_PROMPT_CHARS);
        assertThat((SECTION_PREFIX + text).length()).isLessThanOrEqualTo(MAX_SECTION_CHARS);
        assertThat(registry.text(PromptRegistry.COACH_PAUSE_V1)).isEqualTo(text);
    }
}
