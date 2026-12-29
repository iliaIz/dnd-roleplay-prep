package com.dndprep.ai.internal;

import com.dndprep.prep.AnalysisAvailability;
import org.springframework.stereotype.Component;

@Component
class AnalysisAvailabilityAdapter implements AnalysisAvailability {

    private final TextGenerationGateway gateway;

    AnalysisAvailabilityAdapter(TextGenerationGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public boolean isAvailable() {
        return gateway.isAvailable();
    }
}
