package com.dndprep.character.internal;

import static com.dndprep.shared.web.ProblemDetailExceptionHandler.validationProblem;

import com.dndprep.identity.CurrentUserProvider;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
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
@RequestMapping(value = "/api/v1/campaigns/{campaignId}/characters", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Characters")
@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
@ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
class CharacterController {

    private final CurrentUserProvider users;
    private final CharacterRepository characters;

    CharacterController(CurrentUserProvider users, CharacterRepository characters) {
        this.users = users;
        this.characters = characters;
    }

    @GetMapping
    @Operation(operationId = "listCharacters")
    @ApiResponse(responseCode = "200", description = "Characters of the campaign (updatedAt DESC)")
    CharacterPage list(
        @PathVariable UUID campaignId,
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        return characters.list(ownerId(), campaignId, page, size);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createCharacter", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "201", description = "Created character (version = 1)")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    @ResponseStatus(HttpStatus.CREATED)
    Character create(@PathVariable UUID campaignId, @Valid @RequestBody CharacterCreateRequest request) {
        return characters.create(ownerId(), campaignId, request);
    }

    @GetMapping("/{characterId}")
    @Operation(operationId = "getCharacter")
    @ApiResponse(responseCode = "200", description = "Character")
    Character get(@PathVariable UUID campaignId, @PathVariable UUID characterId) {
        return characters.get(ownerId(), campaignId, characterId);
    }

    @PutMapping(value = "/{characterId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateCharacter", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "200", description = "Updated character (version incremented)")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "412", ref = "#/components/responses/PreconditionFailed")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    Character update(
        @PathVariable UUID campaignId,
        @PathVariable UUID characterId,
        @Valid @RequestBody CharacterUpdateRequest request
    ) {
        return characters.update(ownerId(), campaignId, characterId, request);
    }

    @DeleteMapping("/{characterId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteCharacter", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    void delete(@PathVariable UUID campaignId, @PathVariable UUID characterId) {
        characters.delete(ownerId(), campaignId, characterId);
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
