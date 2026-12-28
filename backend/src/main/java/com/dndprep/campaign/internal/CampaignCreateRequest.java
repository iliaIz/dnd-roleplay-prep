package com.dndprep.campaign.internal;

import com.dndprep.campaign.WorldLaws;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
final class CampaignCreateRequest {

    @NotBlank @Size(min = 1, max = 200)
    public String title;

    @JsonSetter(nulls = Nulls.FAIL)
    @Size(max = 200)
    public String tone = "";

    @JsonSetter(nulls = Nulls.FAIL)
    @Valid
    public WorldLaws worldLaws = WorldLaws.EMPTY;

    public void setTitle(String title) {
        this.title = title == null ? null : title.strip();
    }
}
