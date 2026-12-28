package com.dndprep.campaign.internal;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(enumAsRef = true)
enum LoreEntryType {
    NPC, LOCATION, FACTION, EVENT, SECRET
}
