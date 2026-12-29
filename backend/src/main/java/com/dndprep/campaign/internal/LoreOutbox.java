package com.dndprep.campaign.internal;

import com.dndprep.campaign.LoreEntry;
import com.dndprep.campaign.LoreEntryContentChanged;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
class LoreOutbox {

    private final ApplicationEventPublisher events;

    LoreOutbox(ApplicationEventPublisher events) {
        this.events = events;
    }

    void publish(UUID ownerId, LoreEntry entry) {
        var event = new LoreEntryContentChanged(
            1, entry.id(), entry.campaignId(), ownerId, entry.version(),
            LoreEntryContentChanged.contentHash(entry.title(), entry.content()), Instant.now()
        );
        events.publishEvent(event);
    }
}
