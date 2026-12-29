package com.dndprep.ai.internal;

import com.dndprep.prep.PrepSessionAnalysisRequested;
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
 * Redelivers failed {@code PrepSessionAnalysisRequested} publications through Modulith's
 * resubmission mechanism with exponential backoff and a fixed attempt limit.
 */
@Component
@Profile("!aot-training")
class PostSceneAnalysisRetryScheduler {

    private static final int MAX_BACKOFF_SHIFT = 20;
    private static final Logger log = LoggerFactory.getLogger(PostSceneAnalysisRetryScheduler.class);

    private final IncompleteEventPublications incompletePublications;
    private final TextGenerationGateway gateway;
    private final Duration baseDelay;
    private final boolean enabled;

    PostSceneAnalysisRetryScheduler(
        IncompleteEventPublications incompletePublications,
        TextGenerationGateway gateway,
        @Value("${app.ai.analysis-retry.base-delay:PT5S}") Duration baseDelay,
        @Value("${app.ai.analysis-retry.enabled:true}") boolean enabled
    ) {
        this.incompletePublications = incompletePublications;
        this.gateway = gateway;
        this.baseDelay = baseDelay;
        this.enabled = enabled;
    }

    @Scheduled(
        fixedDelayString = "${app.ai.analysis-retry.interval:PT15S}",
        initialDelayString = "${app.ai.analysis-retry.initial-delay:PT15S}"
    )
    void poll() {
        if (enabled) {
            resubmitDue();
        }
    }

    void resubmitDue() {
        if (!gateway.isAvailable()) {
            return;
        }
        Instant now = Instant.now();
        try {
            incompletePublications.resubmitIncompletePublications(
                ResubmissionOptions.defaults().withFilter(publication ->
                    publication.getEvent() instanceof PrepSessionAnalysisRequested
                        && isDue(publication, now))
            );
        } catch (RuntimeException ex) {
            log.warn("Post-scene analysis resubmission poll failed: error={}", ex.getClass().getSimpleName());
        }
    }

    boolean isDue(EventPublication publication, Instant now) {
        int attempts = publication.getCompletionAttempts();
        if (attempts < 1 || attempts >= PostSceneDirectorListener.MAX_ATTEMPTS) {
            return false;
        }
        return !now.isBefore(publication.getLastPublicationDate().plus(backoff(attempts)));
    }

    Duration backoff(int attempts) {
        int shift = Math.min(Math.max(attempts - 1, 0), MAX_BACKOFF_SHIFT);
        return baseDelay.multipliedBy(1L << shift);
    }
}
