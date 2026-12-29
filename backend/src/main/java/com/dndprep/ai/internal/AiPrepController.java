package com.dndprep.ai.internal;

import com.dndprep.identity.CurrentUserProvider;
import com.dndprep.prep.PrepSession;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(
    value = "/api/v1/campaigns/{campaignId}/characters/{characterId}",
    produces = MediaType.APPLICATION_JSON_VALUE
)
@Tag(name = "AI Prep")
@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
@ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
class AiPrepController {

    private final CurrentUserProvider users;
    private final BlitzService blitz;
    private final ChallengeGenerationService challenges;

    AiPrepController(CurrentUserProvider users, BlitzService blitz, ChallengeGenerationService challenges) {
        this.users = users;
        this.blitz = blitz;
        this.challenges = challenges;
    }

    @PostMapping("/prep-sessions/blitz")
    @Operation(operationId = "startBlitz", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "201", description = "Started BLITZ prep session with the first DIRECTOR question")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    @ApiResponse(responseCode = "502", ref = "#/components/responses/BadGateway")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    @ResponseStatus(HttpStatus.CREATED)
    PrepSession startBlitz(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId
    ) {
        return blitz.start(ownerId(), campaignId, characterId);
    }

    @PostMapping(value = "/prep-sessions/{sessionId}/blitz/turns", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "answerBlitz", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "200", description = "Updated BLITZ prep session")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    @ApiResponse(responseCode = "502", ref = "#/components/responses/BadGateway")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    PrepSession answerBlitz(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @PathVariable UUID sessionId,
        @Valid @RequestBody AnswerBlitzRequest request
    ) {
        return blitz.answer(ownerId(), campaignId, characterId, sessionId, request.content());
    }

    @PostMapping("/challenges/generate")
    @Operation(operationId = "generateChallenges", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "201", description = "Generated 3-5 ACTIVE roleplay challenges")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    @ApiResponse(responseCode = "502", ref = "#/components/responses/BadGateway")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    @ResponseStatus(HttpStatus.CREATED)
    GeneratedChallengesResponse generateChallenges(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId
    ) {
        return challenges.generate(ownerId(), campaignId, characterId);
    }

    private UUID ownerId() {
        return users.requireCurrentUser().userId();
    }
}
