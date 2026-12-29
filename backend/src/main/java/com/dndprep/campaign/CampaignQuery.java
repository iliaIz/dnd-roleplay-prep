package com.dndprep.campaign;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

public interface CampaignQuery {

    Snapshot withPinnedLore(UUID ownerId, UUID campaignId);

    record Snapshot(CampaignSummary campaign, List<LoreEntry> pinnedLore) {}

    @Schema(requiredProperties = {"id", "title", "tone", "worldLaws"})
    record CampaignSummary(UUID id, String title, String tone, WorldLaws worldLaws) {}
}
