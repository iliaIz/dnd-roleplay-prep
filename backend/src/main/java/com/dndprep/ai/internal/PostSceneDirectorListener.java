package com.dndprep.ai.internal;

import com.dndprep.prep.PrepSession;
import com.dndprep.prep.PrepSessionAnalysisRequested;
import com.dndprep.prep.PrepSessionCommand;
import com.dndprep.prep.PrepSessionQuery;
import com.dndprep.prep.PrepSessionStatus;
import java.util.NoSuchElementException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.core.PublicationTargetIdentifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Profile("!aot-training")
class PostSceneDirectorListener {

    static final String LISTENER_ID = "ai.post-scene-director";
    static final PublicationTargetIdentifier TARGET = PublicationTargetIdentifier.of(LISTENER_ID);
    static final int MAX_ATTEMPTS = 3;

    private static final Logger log = LoggerFactory.getLogger(PostSceneDirectorListener.class);

    private final PrepSessionQuery sessions;
    private final PrepSessionCommand prep;
    private final ContextAssembler contextAssembler;
    private final PromptRegistry prompts;
    private final TextGenerationGateway gateway;
    private final AiResponseParser parser;
    private final TextOperationLedger ledger;
    private final EventPublicationRepository publications;
    private final TransactionTemplate transaction;
    private final TransactionTemplate requiresNewTx;

    PostSceneDirectorListener(
        PrepSessionQuery sessions,
        PrepSessionCommand prep,
        ContextAssembler contextAssembler,
        PromptRegistry prompts,
        TextGenerationGateway gateway,
        AiResponseParser parser,
        TextOperationLedger ledger,
        EventPublicationRepository publications,
        PlatformTransactionManager transactionManager
    ) {
        this.sessions = sessions;
        this.prep = prep;
        this.contextAssembler = contextAssembler;
        this.prompts = prompts;
        this.gateway = gateway;
        this.parser = parser;
        this.ledger = ledger;
        this.publications = publications;
        this.transaction = new TransactionTemplate(transactionManager);
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @ApplicationModuleListener(id = LISTENER_ID)
    void on(PrepSessionAnalysisRequested event) {
        PrepSession session;
        try {
            session = sessions.get(event.ownerId(), event.campaignId(), event.characterId(), event.sessionId());
        } catch (NoSuchElementException ex) {
            return;
        }
        if (session.status() != PrepSessionStatus.ANALYZING && session.status() != PrepSessionStatus.FAILED) {
            return;
        }
        PromptRegistry.PromptArtifact prompt = prompts.get(PromptRegistry.POST_SCENE_DIRECTOR);
        if (!gateway.isAvailable()) {
            prep.failAnalysis(event.ownerId(), event.campaignId(), event.characterId(), event.sessionId());
            log.warn("Post-scene analysis skipped without AI gateway: sessionId={}", event.sessionId());
            return;
        }
        int attempt = currentAttempt(event);
        long startNanos = System.nanoTime();
        ContextAssembler.AssembledContext context;
        TextGenerationGateway.Result result;
        com.dndprep.prep.CoachFeedback feedback;
        try {
            context = contextAssembler.assemble(
                event.ownerId(), event.campaignId(), event.characterId(), prompt.text());
            String userMessage = "Транскрипт сцены:\n" + TranscriptFormatter.render(session.transcript().turns());
            result = gateway.generate(new TextGenerationGateway.Request(
                context.text(),
                userMessage,
                StructuredOutputSchemas.postSceneDirector()
            ));
            feedback = parser.parseDirector(result.text(), session.transcript().turns());
        } catch (RuntimeException ex) {
            fail(event, attempt, prompt.version(), startNanos, ex);
            return;
        }
        int latencyMs = elapsedMillis(startNanos);
        try {
            transaction.executeWithoutResult(status -> {
                prep.completeAnalysis(
                    event.ownerId(), event.campaignId(), event.characterId(), event.sessionId(),
                    context.attachedLoreIds(), feedback);
                ledger.success(
                    event.ownerId(), event.sessionId(), AiUsageLedgerRepository.OPERATION_POST_SCENE_ANALYSIS,
                    event.characterId(), prompt.version(), result, latencyMs, attempt);
            });
        } catch (RuntimeException ex) {
            fail(event, attempt, prompt.version(), startNanos, ex);
        }
    }

    private void fail(
        PrepSessionAnalysisRequested event,
        int attempt,
        String promptVersion,
        long startNanos,
        RuntimeException error
    ) {
        int latencyMs = elapsedMillis(startNanos);
        requiresNewTx.executeWithoutResult(status -> {
            prep.failAnalysis(event.ownerId(), event.campaignId(), event.characterId(), event.sessionId());
            ledger.error(
                event.ownerId(), event.sessionId(), AiUsageLedgerRepository.OPERATION_POST_SCENE_ANALYSIS,
                event.characterId(), promptVersion, gateway.model(), latencyMs, attempt);
        });
        if (attempt >= MAX_ATTEMPTS) {
            log.warn(
                "Giving up post-scene analysis after {} attempts: sessionId={}, error={}",
                attempt, event.sessionId(), error.getClass().getSimpleName());
            return;
        }
        log.warn(
            "Post-scene analysis attempt {} failed: sessionId={}, error={}",
            attempt, event.sessionId(), error.getClass().getSimpleName());
        throw error;
    }

    private int currentAttempt(PrepSessionAnalysisRequested event) {
        // Modulith creates publications with completion_attempts = 1 and increments it on each resubmission.
        return publications.findIncompletePublicationsByEventAndTargetIdentifier(event, TARGET)
            .map(EventPublication::getCompletionAttempts)
            .filter(attempts -> attempts > 0)
            .orElse(1);
    }

    private static int elapsedMillis(long startNanos) {
        long millis = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
        return (int) Math.min(Integer.MAX_VALUE, millis);
    }
}
