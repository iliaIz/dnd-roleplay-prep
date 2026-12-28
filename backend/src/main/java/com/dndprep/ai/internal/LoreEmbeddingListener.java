package com.dndprep.ai.internal;

import com.dndprep.campaign.LoreEmbeddingPort;
import com.dndprep.campaign.LoreEntryContentChanged;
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
class LoreEmbeddingListener {

    static final String LISTENER_ID = "ai.lore-embedding";
    static final PublicationTargetIdentifier TARGET = PublicationTargetIdentifier.of(LISTENER_ID);
    static final String PROMPT_VERSION = "lore-embedding-v1";
    static final int MAX_ATTEMPTS = 5;

    private static final Logger log = LoggerFactory.getLogger(LoreEmbeddingListener.class);

    private final LoreEmbeddingPort loreEmbeddings;
    private final EmbeddingGateway gateway;
    private final AiUsageLedgerRepository ledger;
    private final EventPublicationRepository publications;
    private final TransactionTemplate requiresNewTx;

    LoreEmbeddingListener(
        LoreEmbeddingPort loreEmbeddings,
        EmbeddingGateway gateway,
        AiUsageLedgerRepository ledger,
        EventPublicationRepository publications,
        PlatformTransactionManager transactionManager
    ) {
        this.loreEmbeddings = loreEmbeddings;
        this.gateway = gateway;
        this.ledger = ledger;
        this.publications = publications;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @ApplicationModuleListener(id = LISTENER_ID)
    void on(LoreEntryContentChanged event) {
        if (!gateway.isAvailable()) {
            return;
        }
        var maybeSnapshot = loreEmbeddings.findUnembedded(event.loreEntryId());
        if (maybeSnapshot.isEmpty()) {
            return;
        }
        var snapshot = maybeSnapshot.get();
        if (snapshot.version() != event.entryVersion()
            || !snapshot.campaignId().equals(event.campaignId())
            || !snapshot.ownerId().equals(event.ownerId())) {
            return;
        }
        String currentHash = LoreEntryContentChanged.contentHash(snapshot.title(), snapshot.content());
        if (!currentHash.equals(event.contentHash())) {
            return;
        }
        String text = snapshot.title().strip() + "\n" + snapshot.content();
        if (text.isBlank()) {
            return;
        }
        int attempt = currentAttempt(event);
        long startNanos = System.nanoTime();
        try {
            var result = gateway.embed(text);
            int latencyMs = elapsedMillis(startNanos);
            loreEmbeddings.storeIfCurrent(event.loreEntryId(), event.entryVersion(), result.vector(), result.model());
            ledger.recordEmbedding(
                event.ownerId(),
                result.model(),
                PROMPT_VERSION,
                result.inputTokens(),
                latencyMs,
                "SUCCESS",
                event.loreEntryId(),
                event.entryVersion(),
                attempt
            );
        } catch (RuntimeException ex) {
            int latencyMs = elapsedMillis(startNanos);
            // Commit ERROR telemetry independently so it survives rollback when rethrowing for Modulith retry.
            requiresNewTx.executeWithoutResult(status -> ledger.recordEmbedding(
                event.ownerId(),
                gateway.model(),
                PROMPT_VERSION,
                0,
                latencyMs,
                "ERROR",
                event.loreEntryId(),
                event.entryVersion(),
                attempt
            ));
            if (attempt >= MAX_ATTEMPTS) {
                log.warn(
                    "Giving up lore embedding after {} attempts: loreEntryId={}, entryVersion={}, error={}",
                    attempt,
                    event.loreEntryId(),
                    event.entryVersion(),
                    ex.getClass().getSimpleName()
                );
                return;
            }
            log.warn(
                "Lore embedding attempt {} failed: loreEntryId={}, entryVersion={}, error={}",
                attempt,
                event.loreEntryId(),
                event.entryVersion(),
                ex.getClass().getSimpleName()
            );
            throw ex;
        }
    }

    private int currentAttempt(LoreEntryContentChanged event) {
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
