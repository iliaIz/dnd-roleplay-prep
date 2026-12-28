package com.dndprep.campaign.internal;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record WorldLaws(
    @NotNull @Min(1) @Max(1) Integer schemaVersion,
    @ArraySchema(maxItems = 20, schema = @Schema(maxLength = 200))
    @NotNull @Size(max = 20) List<@NotNull @Size(max = 200) String> laws,
    @ArraySchema(maxItems = 20, schema = @Schema(maxLength = 200))
    @NotNull @Size(max = 20) List<@NotNull @Size(max = 200) String> taboos,
    @NotNull @Size(max = 2000) String atmosphere
) {
    static final WorldLaws EMPTY = new WorldLaws(1, List.of(), List.of(), "");
}
