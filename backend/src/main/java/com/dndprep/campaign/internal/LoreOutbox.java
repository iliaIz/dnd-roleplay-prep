package com.dndprep.campaign.internal;

import com.dndprep.campaign.LoreEntry;
import com.dndprep.campaign.LoreEntryContentChanged;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.core.PublicationTargetIdentifier;
import org.springframework.modulith.events.core.TargetEventPublication;
import org.springframework.stereotype.Component;

@Component
class LoreOutbox {

    private static final PublicationTargetIdentifier TARGET = PublicationTargetIdentifier.of("ai.lore-embedding");

    private final ApplicationEventPublisher events;
    private final EventPublicationRepository publications;

    LoreOutbox(ApplicationEventPublisher events, EventPublicationRepository publications) {
        this.events = events;
        this.publications = publications;
    }

    void publish(UUID ownerId, LoreEntry entry) {
        var event = new LoreEntryContentChanged(
            1, entry.id(), entry.campaignId(), ownerId, entry.version(),
            LoreEntryContentChanged.contentHash(entry.title(), entry.content()), Instant.now()
        );
        events.publishEvent(event);
        // Modulith registers only installed listeners. Keep a pending publication for the
        // embedding route even when its @ApplicationModuleListener is not installed yet.
        if (publications.findIncompletePublicationsByEventAndTargetIdentifier(event, TARGET).isEmpty()) {
            publications.create(TargetEventPublication.of(event, TARGET));
        }
    }
}
