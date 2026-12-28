package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.events.EventPublication;

class LoreEmbeddingRetrySchedulerTest {

    private static final Instant PUBLISHED = Instant.parse("2026-01-01T12:00:00Z");
    private final LoreEmbeddingRetryScheduler scheduler =
        new LoreEmbeddingRetryScheduler(null, null, Duration.ofSeconds(5), true);

    @Test
    void waitsExponentiallyGrowingBackoffAfterEachFailedAttempt() {
        assertThat(scheduler.isDue(publication(1, PUBLISHED, null), PUBLISHED.plusSeconds(4))).isFalse();
        assertThat(scheduler.isDue(publication(1, PUBLISHED, null), PUBLISHED.plusSeconds(5))).isTrue();

        Instant firstRetry = PUBLISHED.plusSeconds(5);
        assertThat(scheduler.isDue(publication(2, PUBLISHED, firstRetry), firstRetry.plusSeconds(9))).isFalse();
        assertThat(scheduler.isDue(publication(2, PUBLISHED, firstRetry), firstRetry.plusSeconds(10))).isTrue();

        Instant secondRetry = firstRetry.plusSeconds(10);
        assertThat(scheduler.isDue(publication(3, PUBLISHED, secondRetry), secondRetry.plusSeconds(19))).isFalse();
        assertThat(scheduler.isDue(publication(3, PUBLISHED, secondRetry), secondRetry.plusSeconds(20))).isTrue();

        Instant thirdRetry = secondRetry.plusSeconds(20);
        assertThat(scheduler.isDue(publication(4, PUBLISHED, thirdRetry), thirdRetry.plusSeconds(39))).isFalse();
        assertThat(scheduler.isDue(publication(4, PUBLISHED, thirdRetry), thirdRetry.plusSeconds(40))).isTrue();
    }

    @Test
    void neverResubmitsFinalOrUnknownAttemptCounts() {
        Instant muchLater = PUBLISHED.plus(Duration.ofDays(1));
        assertThat(scheduler.isDue(publication(LoreEmbeddingListener.MAX_ATTEMPTS, PUBLISHED, null), muchLater))
            .isFalse();
        assertThat(scheduler.isDue(publication(0, PUBLISHED, null), muchLater)).isFalse();
    }

    @Test
    void backoffGrowsPerAttempt() {
        assertThat(scheduler.backoff(1)).isEqualTo(Duration.ofSeconds(5));
        assertThat(scheduler.backoff(2)).isEqualTo(Duration.ofSeconds(10));
        assertThat(scheduler.backoff(3)).isEqualTo(Duration.ofSeconds(20));
        assertThat(scheduler.backoff(4)).isEqualTo(Duration.ofSeconds(40));
    }

    private static EventPublication publication(int attempts, Instant published, Instant lastResubmission) {
        return new EventPublication() {
            @Override
            public UUID getIdentifier() {
                return new UUID(0L, 0L);
            }

            @Override
            public Object getEvent() {
                return "event";
            }

            @Override
            public Instant getPublicationDate() {
                return published;
            }

            @Override
            public Optional<Instant> getCompletionDate() {
                return Optional.empty();
            }

            @Override
            public Status getStatus() {
                return Status.FAILED;
            }

            @Override
            public Instant getLastResubmissionDate() {
                return lastResubmission;
            }

            @Override
            public int getCompletionAttempts() {
                return attempts;
            }
        };
    }
}
