package com.dndprep.character.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
record CharacterUpdateRequest(
    @NotBlank @Size(min = 1, max = 200) String name,
    @NotNull @Size(max = 200) String archetype,
    @NotNull @Valid CoreIdentity coreIdentity,
    @NotNull @Valid VoiceProfile voiceProfile,
    @NotNull @Valid SessionState sessionState,
    @NotNull @Min(1) Integer version
) {
    CharacterUpdateRequest {
        if (name != null) {
            name = name.strip();
        }
    }
}
