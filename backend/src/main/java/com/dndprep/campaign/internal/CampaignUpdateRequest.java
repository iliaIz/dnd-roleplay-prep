package com.dndprep.campaign.internal;

import com.dndprep.campaign.WorldLaws;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record CampaignUpdateRequest(
    @NotBlank @Size(min = 1, max = 200) String title,
    @NotNull @Size(max = 200) String tone,
    @NotNull @Valid WorldLaws worldLaws,
    @NotNull @Min(1) Integer version
) {
    CampaignUpdateRequest {
        if (title != null) {
            title = title.strip();
        }
    }
}
