package com.dndprep.campaign.internal;

import static com.dndprep.shared.web.ProblemDetailExceptionHandler.validationProblem;

import com.dndprep.identity.CurrentUserProvider;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;

@RestController
@RequestMapping(value = "/api/v1/campaigns", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Campaigns")
@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
class CampaignController {

    private final CurrentUserProvider users;
    private final CampaignRepository campaigns;

    CampaignController(CurrentUserProvider users, CampaignRepository campaigns) {
        this.users = users;
        this.campaigns = campaigns;
    }

    @GetMapping
    @Operation(operationId = "listCampaigns")
    @ApiResponse(responseCode = "200", description = "Campaigns of the current owner (updatedAt DESC)")
    CampaignPage list(
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        return campaigns.list(ownerId(), page, size);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createCampaign", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "201", description = "Created campaign (version = 1)",
        headers = @Header(name = "Location", schema = @Schema(type = "string")))
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    ResponseEntity<Campaign> create(@Valid @RequestBody CampaignCreateRequest request) {
        Campaign campaign = campaigns.create(ownerId(), request);
        return ResponseEntity.created(URI.create("/api/v1/campaigns/" + campaign.id())).body(campaign);
    }

    @GetMapping("/{campaignId}")
    @Operation(operationId = "getCampaign")
    @ApiResponse(responseCode = "200", description = "Campaign")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
    Campaign get(@PathVariable UUID campaignId) {
        return campaigns.get(ownerId(), campaignId);
    }

    @PutMapping(value = "/{campaignId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateCampaign", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "200", description = "Updated campaign (version incremented)")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
    @ApiResponse(responseCode = "412", ref = "#/components/responses/PreconditionFailed")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    Campaign update(@PathVariable UUID campaignId, @Valid @RequestBody CampaignUpdateRequest request) {
        return campaigns.update(ownerId(), campaignId, request);
    }

    @DeleteMapping("/{campaignId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteCampaign", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "204", description = "Deleted with associated lore entries and characters")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    void delete(@PathVariable UUID campaignId) {
        campaigns.delete(ownerId(), campaignId);
    }

    private UUID ownerId() {
        return users.requireCurrentUser().userId();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadableBody(HttpMessageNotReadableException ex) {
        String field = "body";
        if (ex.getCause() instanceof JacksonException error && !error.getPath().isEmpty()) {
            StringBuilder path = new StringBuilder();
            for (var entry : error.getPath()) {
                if (entry.getPropertyName() != null) {
                    if (!path.isEmpty()) {
                        path.append('.');
                    }
                    path.append(entry.getPropertyName());
                } else {
                    path.append('[').append(entry.getIndex()).append(']');
                }
            }
            field = path.toString();
        }
        return validationProblem(Map.of(field, "Invalid JSON or unexpected field"));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidPage(HandlerMethodValidationException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (var result : ex.getParameterValidationResults()) {
            errors.put(result.getMethodParameter().getParameterName(),
                result.getResolvableErrors().getFirst().getDefaultMessage());
        }
        return validationProblem(errors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidParameter(MethodArgumentTypeMismatchException ex) {
        return validationProblem(Map.of(ex.getName(), "Invalid parameter"));
    }
}
