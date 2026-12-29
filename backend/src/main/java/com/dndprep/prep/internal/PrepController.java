package com.dndprep.prep.internal;

import com.dndprep.identity.CurrentUserProvider;
import com.dndprep.prep.PrepSession;
import com.dndprep.prep.PrepSessionPage;
import com.dndprep.prep.RoleplayChallenge;
import com.dndprep.prep.RoleplayChallengePage;
import com.dndprep.prep.RoleplayChallengeStatus;
import com.dndprep.prep.TranscriptTurnInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(
    value = "/api/v1/campaigns/{campaignId}/characters/{characterId}",
    produces = MediaType.APPLICATION_JSON_VALUE
)
@Tag(name = "Prep")
@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
@ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
class PrepController {

    private final CurrentUserProvider users;
    private final PrepService prep;

    PrepController(CurrentUserProvider users, PrepService prep) {
        this.users = users;
        this.prep = prep;
    }

    @GetMapping("/prep-sessions")
    @Operation(operationId = "listPrepSessions")
    @ApiResponse(responseCode = "200", description = "Prep sessions of the character (createdAt DESC, id ASC)")
    PrepSessionPage list(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        return prep.list(ownerId(), campaignId, characterId, page, size);
    }

    @PostMapping(value = "/prep-sessions/live-scene", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createLiveScene", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "201", description = "Created LIVE_SCENE prep session")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    @ResponseStatus(HttpStatus.CREATED)
    PrepSession createLiveScene(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @Valid @RequestBody TranscriptRequest request
    ) {
        return prep.createLiveScene(ownerId(), campaignId, characterId, inputs(request));
    }

    @PostMapping("/prep-sessions/live-scene/voice")
    @Operation(
        operationId = "createVoiceScene",
        summary = "Создать голосовую сцену (LIVE_SCENE, ACTIVE, promptVersion=live_scene_v1)",
        parameters = @Parameter(ref = "#/components/parameters/CsrfToken")
    )
    @ApiResponse(responseCode = "201", description = "Created voice LIVE_SCENE prep session")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    @ResponseStatus(HttpStatus.CREATED)
    PrepSession createVoiceScene(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId
    ) {
        return prep.createVoiceScene(ownerId(), campaignId, characterId);
    }

    @GetMapping("/prep-sessions/{sessionId}")
    @Operation(operationId = "getPrepSession")
    @ApiResponse(responseCode = "200", description = "Prep session")
    PrepSession get(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @PathVariable UUID sessionId
    ) {
        return prep.get(ownerId(), campaignId, characterId, sessionId);
    }

    @PutMapping(value = "/prep-sessions/{sessionId}/transcript", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "replaceTranscript", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "200", description = "Replaced transcript of an ACTIVE LIVE_SCENE session")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    PrepSession replaceTranscript(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @PathVariable UUID sessionId,
        @Valid @RequestBody TranscriptRequest request
    ) {
        return prep.replaceTranscript(ownerId(), campaignId, characterId, sessionId, inputs(request));
    }

    @PostMapping("/prep-sessions/{sessionId}/analyze")
    @Operation(operationId = "analyzePrepSession", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "202", description = "Prep session moved to ANALYZING; analysis queued in Outbox")
    @ApiResponse(responseCode = "400", description = "Empty transcript or invalid session status")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    @ResponseStatus(HttpStatus.ACCEPTED)
    PrepSession analyze(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @PathVariable UUID sessionId
    ) {
        return prep.markAnalyzing(ownerId(), campaignId, characterId, sessionId);
    }

    @GetMapping("/challenges")
    @Operation(operationId = "listChallenges")
    @ApiResponse(responseCode = "200", description = "Roleplay challenges (createdAt DESC, id ASC)")
    RoleplayChallengePage listChallenges(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @RequestParam(required = false) RoleplayChallengeStatus status,
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        return prep.listChallenges(ownerId(), campaignId, characterId, status, page, size);
    }

    @PutMapping(value = "/challenges/{challengeId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateChallengeStatus", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "200", description = "Updated roleplay challenge status")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    RoleplayChallenge updateChallengeStatus(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @PathVariable UUID challengeId,
        @Valid @RequestBody UpdateChallengeStatusRequest request
    ) {
        return prep.updateChallengeStatus(ownerId(), campaignId, characterId, challengeId, request.status());
    }

    private UUID ownerId() {
        return users.requireCurrentUser().userId();
    }

    private static List<TranscriptTurnInput> inputs(TranscriptRequest request) {
        return request.turns().stream()
            .map(turn -> new TranscriptTurnInput(turn.role(), turn.content()))
            .toList();
    }
}
