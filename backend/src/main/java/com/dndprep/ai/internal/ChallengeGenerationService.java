package com.dndprep.ai.internal;

import com.dndprep.prep.NewChallenge;
import com.dndprep.prep.PrepSessionCommand;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class ChallengeGenerationService {

    private static final Logger log = LoggerFactory.getLogger(ChallengeGenerationService.class);

    private final PrepSessionCommand prep;
    private final ContextAssembler contextAssembler;
    private final PromptRegistry prompts;
    private final TextGenerationGateway gateway;
    private final AiResponseParser parser;
    private final TextOperationLedger ledger;

    ChallengeGenerationService(
        PrepSessionCommand prep,
        ContextAssembler contextAssembler,
        PromptRegistry prompts,
        TextGenerationGateway gateway,
        AiResponseParser parser,
        TextOperationLedger ledger
    ) {
        this.prep = prep;
        this.contextAssembler = contextAssembler;
        this.prompts = prompts;
        this.gateway = gateway;
        this.parser = parser;
        this.ledger = ledger;
    }

    GeneratedChallengesResponse generate(UUID ownerId, UUID campaignId, UUID characterId) {
        PromptRegistry.PromptArtifact prompt = prompts.get(PromptRegistry.CHALLENGES);
        ContextAssembler.AssembledContext context = contextAssembler.assemble(
            ownerId, campaignId, characterId, prompt.text());
        if (!gateway.isAvailable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI is not available");
        }
        long startNanos = System.nanoTime();
        TextGenerationGateway.Result result;
        List<NewChallenge> challenges;
        try {
            result = gateway.generate(new TextGenerationGateway.Request(
                context.text(),
                "Сгенерируй 3–5 задачек на отыгрыш для этого персонажа.",
                StructuredOutputSchemas.challenges()
            ));
            challenges = parser.parseChallenges(result.text());
        } catch (RuntimeException ex) {
            int latencyMs = elapsedMillis(startNanos);
            ledger.error(ownerId, null, AiUsageLedgerRepository.OPERATION_CHALLENGES, characterId,
                prompt.version(), gateway.model(), latencyMs, null);
            log.warn("Challenge generation failed: characterId={}, error={}", characterId, ex.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "AI generation failed");
        }
        PrepSessionCommand.GeneratedChallenges generated = prep.createGeneratedChallenges(
            ownerId, campaignId, characterId, prompt.version(), context.attachedLoreIds(), challenges);
        ledger.success(ownerId, generated.sessionId(), AiUsageLedgerRepository.OPERATION_CHALLENGES,
            characterId, prompt.version(), result, elapsedMillis(startNanos), null);
        return new GeneratedChallengesResponse(generated.sessionId(), generated.challenges());
    }

    private static int elapsedMillis(long startNanos) {
        long millis = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
        return (int) Math.min(Integer.MAX_VALUE, millis);
    }
}
