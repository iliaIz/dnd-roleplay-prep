package com.dndprep.ai.internal;

import com.dndprep.prep.PrepSession;
import com.dndprep.prep.PrepSessionCommand;
import com.dndprep.prep.PrepSessionMode;
import com.dndprep.prep.PrepSessionQuery;
import com.dndprep.prep.PrepSessionStatus;
import com.dndprep.prep.SessionAnchors;
import com.dndprep.prep.TranscriptTurn;
import com.dndprep.prep.TranscriptTurnRole;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class BlitzService {

    static final int MIN_PLAYER_ANSWERS_TO_COMPLETE = 5;
    static final int FORCED_COMPLETION_ANSWER = 7;

    private static final Logger log = LoggerFactory.getLogger(BlitzService.class);

    private final PrepSessionQuery sessions;
    private final PrepSessionCommand prep;
    private final ContextAssembler contextAssembler;
    private final PromptRegistry prompts;
    private final TextGenerationGateway gateway;
    private final AiResponseParser parser;
    private final TextOperationLedger ledger;

    BlitzService(
        PrepSessionQuery sessions,
        PrepSessionCommand prep,
        ContextAssembler contextAssembler,
        PromptRegistry prompts,
        TextGenerationGateway gateway,
        AiResponseParser parser,
        TextOperationLedger ledger
    ) {
        this.sessions = sessions;
        this.prep = prep;
        this.contextAssembler = contextAssembler;
        this.prompts = prompts;
        this.gateway = gateway;
        this.parser = parser;
        this.ledger = ledger;
    }

    PrepSession start(UUID ownerId, UUID campaignId, UUID characterId) {
        PromptRegistry.PromptArtifact prompt = prompts.get(PromptRegistry.BLITZ);
        ContextAssembler.AssembledContext context = contextAssembler.assemble(
            ownerId, campaignId, characterId, prompt.text());
        if (!gateway.isAvailable()) {
            throw unavailable();
        }
        long startNanos = System.nanoTime();
        TextGenerationGateway.Result result;
        AiResponseParser.BlitzOutput output;
        try {
            result = gateway.generate(new TextGenerationGateway.Request(
                context.text(),
                "Начни блиц-настройку и задай первый вопрос.",
                StructuredOutputSchemas.blitz()
            ));
            output = parser.parseBlitz(result.text());
        } catch (RuntimeException ex) {
            int latencyMs = elapsedMillis(startNanos);
            ledger.error(ownerId, null, AiUsageLedgerRepository.OPERATION_BLITZ, characterId,
                prompt.version(), gateway.model(), latencyMs, null);
            log.warn("Blitz start failed: characterId={}, error={}", characterId, ex.getClass().getSimpleName());
            throw badGateway();
        }
        PrepSession session = prep.createBlitzSession(
            ownerId, campaignId, characterId, prompt.version(), context.attachedLoreIds(), output.reply());
        ledger.success(ownerId, session.id(), AiUsageLedgerRepository.OPERATION_BLITZ, characterId,
            prompt.version(), result, elapsedMillis(startNanos), null);
        return session;
    }

    PrepSession answer(UUID ownerId, UUID campaignId, UUID characterId, UUID sessionId, String content) {
        PrepSession session = sessions.get(ownerId, campaignId, characterId, sessionId);
        if (session.mode() != PrepSessionMode.BLITZ || session.status() != PrepSessionStatus.ACTIVE) {
            throw new IllegalArgumentException("Blitz turn requires an ACTIVE BLITZ session");
        }
        String playerContent = content.strip();
        if (playerContent.isEmpty()) {
            throw new IllegalArgumentException("Player answer must not be blank");
        }
        PromptRegistry.PromptArtifact prompt = prompts.get(session.promptVersion());
        ContextAssembler.AssembledContext context = contextAssembler.assemble(
            ownerId, campaignId, characterId, prompt.text());
        if (!gateway.isAvailable()) {
            throw unavailable();
        }

        List<TranscriptTurn> existing = session.transcript().turns();
        List<TranscriptTurn> history = new ArrayList<>(existing);
        history.add(PrepSessionTranscript.turn(TranscriptTurnRole.PLAYER, playerContent));
        long startNanos = System.nanoTime();
        TextGenerationGateway.Result result;
        AiResponseParser.BlitzOutput output;
        try {
            result = gateway.generate(new TextGenerationGateway.Request(
                context.text(),
                TranscriptFormatter.render(history),
                StructuredOutputSchemas.blitz()
            ));
            output = parser.parseBlitz(result.text());
        } catch (RuntimeException ex) {
            int latencyMs = elapsedMillis(startNanos);
            ledger.error(ownerId, sessionId, AiUsageLedgerRepository.OPERATION_BLITZ, characterId,
                prompt.version(), gateway.model(), latencyMs, null);
            log.warn("Blitz turn failed: sessionId={}, error={}", sessionId, ex.getClass().getSimpleName());
            throw badGateway();
        }

        long playerAnswers = existing.stream()
            .filter(turn -> turn.role() == TranscriptTurnRole.PLAYER)
            .count() + 1;
        boolean complete = (output.complete() && playerAnswers >= MIN_PLAYER_ANSWERS_TO_COMPLETE)
            || playerAnswers >= FORCED_COMPLETION_ANSWER;
        SessionAnchors anchors = new SessionAnchors(1, output.anchors());
        PrepSession updated = prep.applyBlitzTurn(
            ownerId, campaignId, characterId, sessionId, playerContent, output.reply(), complete, anchors);
        ledger.success(ownerId, sessionId, AiUsageLedgerRepository.OPERATION_BLITZ, characterId,
            prompt.version(), result, elapsedMillis(startNanos), null);
        return updated;
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI is not available");
    }

    private static ResponseStatusException badGateway() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "AI generation failed");
    }

    private static int elapsedMillis(long startNanos) {
        long millis = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
        return (int) Math.min(Integer.MAX_VALUE, millis);
    }
}
