package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LoreSearchServiceTest {

    @Test
    void perBranchLimitFollowsPageFormulaWithinCap() {
        assertThat(LoreSearchService.perBranchLimit(0, 20)).isEqualTo(50);
        assertThat(LoreSearchService.perBranchLimit(2, 20)).isEqualTo(60);
        assertThat(LoreSearchService.perBranchLimit(50, 20)).isEqualTo(LoreSearchService.MAX_PER_BRANCH);
    }

    @Test
    void perBranchLimitIsCappedForHugePages() {
        assertThat(LoreSearchService.perBranchLimit(Integer.MAX_VALUE, 100))
            .isEqualTo(LoreSearchService.MAX_PER_BRANCH);
    }
}
