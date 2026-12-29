package com.dndprep.campaign.internal;

import com.dndprep.campaign.CampaignQuery;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CampaignQueryService implements CampaignQuery {

    private final CampaignRepository campaigns;
    private final LoreRepository lore;

    CampaignQueryService(CampaignRepository campaigns, LoreRepository lore) {
        this.campaigns = campaigns;
        this.lore = lore;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot withPinnedLore(UUID ownerId, UUID campaignId) {
        var campaign = campaigns.get(ownerId, campaignId);
        var summary = new CampaignSummary(campaign.id(), campaign.title(), campaign.tone(), campaign.worldLaws());
        return new Snapshot(summary, lore.pinned(ownerId, campaignId));
    }
}
