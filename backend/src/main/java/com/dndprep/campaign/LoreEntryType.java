package com.dndprep.campaign;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(enumAsRef = true)
public enum LoreEntryType {
    NPC, LOCATION, FACTION, EVENT, SECRET
}
