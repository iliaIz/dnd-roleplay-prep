package com.dndprep.character.internal;

import com.dndprep.campaign.CampaignQuery;
import com.dndprep.identity.CurrentUserProvider;
import com.dndprep.prep.RoleplayChallengeQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Cheat Sheet")
@SecurityRequirement(name = "sessionCookie")
class CheatSheetController {

    private final CurrentUserProvider users;
    private final CharacterRepository characters;
    private final CampaignQuery campaigns;
    private final RoleplayChallengeQuery challenges;

    CheatSheetController(
        CurrentUserProvider users,
        CharacterRepository characters,
        CampaignQuery campaigns,
        RoleplayChallengeQuery challenges
    ) {
        this.users = users;
        this.characters = characters;
        this.campaigns = campaigns;
        this.challenges = challenges;
    }

    @GetMapping(value = "/api/v1/campaigns/{campaignId}/characters/{characterId}/cheat-sheet",
        produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getCheatSheet")
    @ApiResponse(responseCode = "200", description = "Read-only Cheat Sheet")
    @ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    CheatSheet get(@PathVariable UUID campaignId, @PathVariable UUID characterId) {
        UUID ownerId = users.requireCurrentUser().userId();
        var character = characters.get(ownerId, campaignId, characterId);
        var snapshot = campaigns.withPinnedLore(ownerId, campaignId);
        var activeChallenges = challenges.activeByCharacter(ownerId, campaignId, characterId);
        return new CheatSheet(character, snapshot.campaign(), snapshot.pinnedLore(), activeChallenges);
    }
}
