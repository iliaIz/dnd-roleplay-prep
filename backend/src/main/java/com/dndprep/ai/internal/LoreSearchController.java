package com.dndprep.ai.internal;

import static com.dndprep.shared.web.ProblemDetailExceptionHandler.validationProblem;

import com.dndprep.campaign.LoreEntryType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.beans.PropertyEditorSupport;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping(value = "/api/v1/campaigns/{campaignId}/lore", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Lore")
@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
@ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
class LoreSearchController {

    private final LoreSearchService search;

    LoreSearchController(LoreSearchService search) {
        this.search = search;
    }

    @InitBinder("tag")
    void normalizeTag(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                setValue(text.strip().toLowerCase(Locale.ROOT));
            }
        });
    }

    @InitBinder("entryType")
    void bindEntryType(WebDataBinder binder) {
        // Strict enum filter: an empty or unknown value is a 400, not an omitted filter.
        binder.registerCustomEditor(LoreEntryType.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                setValue(LoreEntryType.valueOf(text));
            }
        });
    }

    @GetMapping("/search")
    @Operation(operationId = "searchLore")
    @ApiResponse(responseCode = "200", description = "Hybrid search results (RRF k=60, equal weights), score DESC")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    LoreSearchPage search(
        @PathVariable UUID campaignId,
        @Parameter(description = "Trimmed; blank or longer than 200 chars -> 400.",
            schema = @Schema(type = "string", minLength = 1, maxLength = 200))
        @RequestParam String q,
        @RequestParam(required = false) @Nullable LoreEntryType entryType,
        @Parameter(description = "Normalized on the server (trim + lowercase).",
            schema = @Schema(type = "string", minLength = 1, maxLength = 50))
        @RequestParam(required = false) @Size(min = 1, max = 50) @Nullable String tag,
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        return search.search(campaignId, q, entryType, tag, page, size);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidParameters(HandlerMethodValidationException ex) {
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

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ProblemDetail missingParameter(MissingServletRequestParameterException ex) {
        return validationProblem(Map.of(ex.getParameterName(), "Required parameter is missing"));
    }

    @ExceptionHandler(InvalidSearchQueryException.class)
    ProblemDetail invalidQuery(InvalidSearchQueryException ex) {
        return validationProblem(Map.of(ex.field(), ex.getMessage()));
    }
}
