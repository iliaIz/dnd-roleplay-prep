package com.dndprep.campaign.internal;

import com.dndprep.campaign.LoreEntryType;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record LoreEntryUpdateRequest(
    @NotNull LoreEntryType entryType,
    @NotBlank @Size(min = 1, max = 200) String title,
    @NotNull @Size(max = 20000) String content,
    @JsonSetter(contentNulls = Nulls.FAIL)
    @ArraySchema(maxItems = 20, schema = @Schema(maxLength = 50))
    @NotNull @Size(max = 20) List<@Size(max = 50) String> tags,
    @NotNull Boolean pinned,
    @NotNull @Min(1) Integer version
) {
    LoreEntryUpdateRequest {
        if (title != null) {
            title = title.strip();
        }
        if (tags != null) {
            tags = LoreTags.normalize(tags);
        }
    }
}
