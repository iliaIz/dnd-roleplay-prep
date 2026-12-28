package com.dndprep;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTest {

    @Test
    void verifiesModuleBoundariesAndDependencies() {
        ApplicationModules.of(DndPrepApplication.class).verify();
    }
}
