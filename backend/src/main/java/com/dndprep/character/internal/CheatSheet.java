package com.dndprep.character.internal;

import com.dndprep.campaign.CampaignQuery.CampaignSummary;
import com.dndprep.campaign.LoreEntry;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = {"character", "campaign", "pinnedLore", "activeChallenges"})
record CheatSheet(
    Character character,
    @Schema(schemaResolution = Schema.SchemaResolution.INLINE) CampaignSummary campaign,
    @ArraySchema(arraySchema = @Schema(description = "All pinned entries of the campaign, updatedAt DESC, id ASC"))
    List<LoreEntry> pinnedLore,
    @ArraySchema(arraySchema = @Schema(description = "Always empty in stage 2 (prep module is out of scope)"))
    List<RoleplayChallenge> activeChallenges
) {}
