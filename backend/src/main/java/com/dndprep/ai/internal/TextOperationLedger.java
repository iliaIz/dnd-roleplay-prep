package com.dndprep.ai.internal;

import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
class TextOperationLedger {

    private final AiUsageLedgerRepository ledger;

    TextOperationLedger(AiUsageLedgerRepository ledger) {
        this.ledger = ledger;
    }

    void success(
        UUID ownerId,
        @Nullable UUID prepSessionId,
        String operation,
        UUID characterId,
        String promptVersion,
        TextGenerationGateway.Result result,
        int latencyMs,
        @Nullable Integer attempt
    ) {
        ledger.recordTextOperation(
            ownerId,
            prepSessionId,
            operation,
            result.model(),
            promptVersion,
            result.inputTokens(),
            result.outputTokens(),
            latencyMs,
            "SUCCESS",
            characterId,
            attempt
        );
    }

    void error(
        UUID ownerId,
        @Nullable UUID prepSessionId,
        String operation,
        UUID characterId,
        String promptVersion,
        String model,
        int latencyMs,
        @Nullable Integer attempt
    ) {
        ledger.recordTextOperation(
            ownerId,
            prepSessionId,
            operation,
            model,
            promptVersion,
            0,
            0,
            latencyMs,
            "ERROR",
            characterId,
            attempt
        );
    }
}
