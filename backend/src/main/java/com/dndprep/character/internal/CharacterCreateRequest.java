package com.dndprep.character.internal;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
final class CharacterCreateRequest {

    @NotBlank @Size(min = 1, max = 200)
    public String name;

    @JsonSetter(nulls = Nulls.FAIL)
    @Size(max = 200)
    public String archetype = "";

    @NotNull @Valid
    public CoreIdentity coreIdentity;

    @NotNull @Valid
    public VoiceProfile voiceProfile;

    @NotNull @Valid
    public SessionState sessionState;

    public void setName(String name) {
        this.name = name == null ? null : name.strip();
    }
}
