package com.dndprep.character.internal;

import static com.dndprep.character.internal.StringLists.withoutEmptyStrings;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record SessionState(
    @NotNull @Min(1) @Max(1) Integer schemaVersion,
    @NotNull @Size(max = 1000) String emotionalTone,
    @NotNull @Size(max = StringLists.MAX_ITEMS) List<@NotNull @Size(max = StringLists.MAX_LENGTH) String> activeHooks
) {
    SessionState normalized() {
        return new SessionState(schemaVersion, emotionalTone,
            withoutEmptyStrings(activeHooks));
    }
}
