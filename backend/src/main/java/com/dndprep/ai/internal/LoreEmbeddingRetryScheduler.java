package com.dndprep.ai.internal;

import com.dndprep.campaign.LoreEntryContentChanged;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Redelivers failed {@code LoreEntryContentChanged} publications through Modulith's resubmission
 * mechanism. Each failed attempt waits an exponentially growing delay before the next attempt;
 * after {@link LoreEmbeddingListener#MAX_ATTEMPTS} the listener acknowledges the publication itself,
 * so it is never resubmitted again.
 */
@Component
@Profile("!aot-training")
class LoreEmbeddingRetryScheduler {

    private static final int MAX_BACKOFF_SHIFT = 20;
    private static final Logger log = LoggerFactory.getLogger(LoreEmbeddingRetryScheduler.class);

    private final IncompleteEventPublications incompletePublications;
    private final EmbeddingGateway gateway;
    private final Duration baseDelay;
    private final boolean enabled;

    LoreEmbeddingRetryScheduler(
        IncompleteEventPublications incompletePublications,
        EmbeddingGateway gateway,
        @Value("${app.ai.embedding-retry.base-delay:PT5S}") Duration baseDelay,
        @Value("${app.ai.embedding-retry.enabled:true}") boolean enabled
    ) {
        this.incompletePublications = incompletePublications;
        this.gateway = gateway;
        this.baseDelay = baseDelay;
        this.enabled = enabled;
    }

    @Scheduled(
        fixedDelayString = "${app.ai.embedding-retry.interval:PT15S}",
        initialDelayString = "${app.ai.embedding-retry.initial-delay:PT15S}"
    )
    void poll() {
        if (enabled) {
            resubmitDue();
        }
    }

    /** Resubmits every failed publication whose attempt backoff has elapsed. */
    void resubmitDue() {
        if (!gateway.isAvailable()) {
            return;
        }
        Instant now = Instant.now();
        try {
            incompletePublications.resubmitIncompletePublications(
                ResubmissionOptions.defaults().withFilter(publication ->
                    publication.getEvent() instanceof LoreEntryContentChanged
                        && isDue(publication, now))
            );
        } catch (RuntimeException ex) {
            log.warn("Lore embedding resubmission poll failed: error={}", ex.getClass().getSimpleName());
        }
    }

    boolean isDue(EventPublication publication, Instant now) {
        int attempts = publication.getCompletionAttempts();
        if (attempts < 1 || attempts >= LoreEmbeddingListener.MAX_ATTEMPTS) {
            return false;
        }
        return !now.isBefore(publication.getLastPublicationDate().plus(backoff(attempts)));
    }

    Duration backoff(int attempts) {
        int shift = Math.min(Math.max(attempts - 1, 0), MAX_BACKOFF_SHIFT);
        return baseDelay.multipliedBy(1L << shift);
    }
}
