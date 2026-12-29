package com.dndprep.campaign.internal;

import com.dndprep.campaign.LoreEntryType;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
final class LoreEntryCreateRequest {

    @NotNull
    public LoreEntryType entryType;

    @NotBlank @Size(min = 1, max = 200)
    public String title;

    @JsonSetter(nulls = Nulls.FAIL)
    @Size(max = 20000)
    public String content = "";

    @ArraySchema(maxItems = 20, schema = @Schema(maxLength = 50))
    @Size(max = 20)
    public List<@Size(max = 50) String> tags = List.of();

    @JsonSetter(nulls = Nulls.FAIL)
    @Schema(defaultValue = "false")
    public boolean pinned;

    public void setTitle(String title) {
        this.title = title == null ? null : title.strip();
    }

    @JsonSetter(nulls = Nulls.FAIL, contentNulls = Nulls.FAIL)
    public void setTags(List<String> tags) {
        this.tags = LoreTags.normalize(tags);
    }
}
