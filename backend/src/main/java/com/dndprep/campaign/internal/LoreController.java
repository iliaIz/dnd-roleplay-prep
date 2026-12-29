package com.dndprep.campaign.internal;

import com.dndprep.campaign.LoreEntry;
import com.dndprep.campaign.LoreEntryType;
import com.dndprep.identity.CurrentUserProvider;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.beans.PropertyEditorSupport;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.propertyeditors.CustomBooleanEditor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/campaigns/{campaignId}/lore", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Lore")
@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
@ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
class LoreController extends CampaignRequestErrors {

    private final CurrentUserProvider users;
    private final LoreRepository lore;

    LoreController(CurrentUserProvider users, LoreRepository lore) {
        this.users = users;
        this.lore = lore;
    }

    @InitBinder("tag")
    void normalizeTag(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                setValue(LoreTags.normalize(text));
            }
        });
    }

    @InitBinder("pinned")
    void bindPinned(WebDataBinder binder) {
        binder.registerCustomEditor(Boolean.class, new CustomBooleanEditor("true", "false", false));
    }

    @InitBinder("entryType")
    void bindEntryType(WebDataBinder binder) {
        // Spring's default enum converter treats an empty filter as an omitted one.
        binder.registerCustomEditor(LoreEntryType.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                setValue(LoreEntryType.valueOf(text));
            }
        });
    }

    @GetMapping
    @Operation(operationId = "listLoreEntries")
    @ApiResponse(responseCode = "200", description = "Lore entries of the campaign (pinned DESC, updatedAt DESC, id)")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    LoreEntryPage list(
        @PathVariable UUID campaignId,
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
        @RequestParam(required = false) @Nullable LoreEntryType entryType,
        @Parameter(description = "Normalized on the server (trim + lowercase).")
        @RequestParam(required = false) @Size(min = 1, max = 50) @Nullable String tag,
        @RequestParam(required = false) @Nullable Boolean pinned
    ) {
        return lore.list(ownerId(), campaignId, page, size, entryType, tag, pinned);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createLoreEntry", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "201", description = "Created lore entry (version = 1, embedding NULL, outbox event committed)")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    LoreEntry create(@PathVariable UUID campaignId, @Valid @RequestBody LoreEntryCreateRequest request) {
        return lore.create(ownerId(), campaignId, request);
    }

    @GetMapping("/{entryId}")
    @Operation(operationId = "getLoreEntry")
    @ApiResponse(responseCode = "200", description = "Lore entry")
    LoreEntry get(@PathVariable UUID campaignId, @PathVariable UUID entryId) {
        return lore.get(ownerId(), campaignId, entryId);
    }

    @PutMapping(value = "/{entryId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateLoreEntry", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "200", description = "Updated lore entry (version incremented)")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ValidationError")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "412", ref = "#/components/responses/PreconditionFailed")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    LoreEntry update(@PathVariable UUID campaignId, @PathVariable UUID entryId,
                     @Valid @RequestBody LoreEntryUpdateRequest request) {
        return lore.update(ownerId(), campaignId, entryId, request);
    }

    @DeleteMapping("/{entryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteLoreEntry", parameters = @Parameter(ref = "#/components/parameters/CsrfToken"))
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "429", ref = "#/components/responses/TooManyRequests")
    void delete(@PathVariable UUID campaignId, @PathVariable UUID entryId) {
        lore.delete(ownerId(), campaignId, entryId);
    }

    private UUID ownerId() {
        return users.requireCurrentUser().userId();
    }
}
