package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.dndprep.campaign.CampaignQuery;
import com.dndprep.campaign.LoreEntry;
import com.dndprep.campaign.LoreEntryType;
import com.dndprep.campaign.WorldLaws;
import com.dndprep.character.CharacterContextQuery;
import com.dndprep.character.CharacterContextQuery.CharacterContext;
import com.dndprep.character.CharacterContextQuery.CoreIdentity;
import com.dndprep.character.CharacterContextQuery.SessionState;
import com.dndprep.character.CharacterContextQuery.VoiceProfile;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ContextAssemblerTest {

    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID CAMPAIGN = UUID.randomUUID();
    private static final UUID CHARACTER = UUID.randomUUID();

    @Test
    void assemblesAllSectionsWithinBudgetAndKeepsAllAvailablePinnedNotes() {
        List<LoreEntry> pinned = lore(3, "Длинное описание мира ".repeat(120));
        ContextAssembler assembler = assembler(character("Цель", "Тихий темп"), pinned);

        ContextAssembler.AssembledContext context = assembler.assemble(OWNER, CAMPAIGN, CHARACTER, "Инструкция");

        assertThat(context.text()).contains("### Инструкция режима", "Инструкция");
        assertThat(context.text()).contains("### Core Identity", "Цель", "Принцип");
        assertThat(context.text()).contains("### Voice Profile", "Тихий темп", "Оборот");
        assertThat(context.text()).contains("### Session State", "Решимость", "Крючок");
        assertThat(context.attachedLoreIds()).containsExactlyElementsOf(pinned.stream().map(LoreEntry::id).toList());
        assertThat(context.text().length()).isLessThanOrEqualTo(ContextAssembler.MAX_CHARS);
        assertThat(context.estimatedTokens()).isEqualTo((context.text().length() + 2) / 3);
        assertThat(context.estimatedTokens()).isLessThanOrEqualTo(ContextAssembler.MAX_TOKENS);
    }

    @Test
    void selectsAtMostFivePinnedNotesAndTruncatesLongContentDeterministically() {
        List<LoreEntry> pinned = lore(7, "Содержимое заметки ".repeat(200));
        ContextAssembler assembler = assembler(character("Цель", "Темп"), pinned);

        ContextAssembler.AssembledContext first = assembler.assemble(OWNER, CAMPAIGN, CHARACTER, "Режим");
        ContextAssembler.AssembledContext second = assembler.assemble(OWNER, CAMPAIGN, CHARACTER, "Режим");

        assertThat(first.attachedLoreIds()).hasSize(5);
        assertThat(first.attachedLoreIds()).containsExactlyElementsOf(
            pinned.stream().limit(5).map(LoreEntry::id).toList());
        assertThat(first.text()).isEqualTo(second.text());
        assertThat(first.estimatedTokens()).isLessThanOrEqualTo(ContextAssembler.MAX_TOKENS);
        assertThat(first.text()).contains("…");
    }

    @Test
    void includesEmptyLoreBlockWhenNoPinnedNotes() {
        ContextAssembler assembler = assembler(character("Цель", "Темп"), List.of());

        ContextAssembler.AssembledContext context = assembler.assemble(OWNER, CAMPAIGN, CHARACTER, "Режим");

        assertThat(context.attachedLoreIds()).isEmpty();
        assertThat(context.text()).doesNotContain("### Lore:");
        assertThat(context.estimatedTokens()).isLessThanOrEqualTo(ContextAssembler.MAX_TOKENS);
    }

    private static ContextAssembler assembler(CharacterContext character, List<LoreEntry> pinned) {
        CharacterContextQuery characters = new CharacterContextQuery() {
            @Override
            public CharacterContext load(UUID ownerId, UUID campaignId, UUID characterId) {
                assertThat(ownerId).isEqualTo(OWNER);
                assertThat(campaignId).isEqualTo(CAMPAIGN);
                assertThat(characterId).isEqualTo(CHARACTER);
                return character;
            }
        };
        CampaignQuery campaigns = new CampaignQuery() {
            @Override
            public Snapshot withPinnedLore(UUID ownerId, UUID campaignId) {
                assertThat(ownerId).isEqualTo(OWNER);
                assertThat(campaignId).isEqualTo(CAMPAIGN);
                return new Snapshot(
                    new CampaignQuery.CampaignSummary(CAMPAIGN, "Campaign", "Tone", WorldLaws.EMPTY),
                    pinned
                );
            }
        };
        return new ContextAssembler(characters, campaigns);
    }

    private static CharacterContext character(String goal, String pace) {
        return new CharacterContext(
            CHARACTER,
            CAMPAIGN,
            "Alden",
            "Chronicler",
            new CoreIdentity(goal, "Рана", List.of("Принцип"), List.of(), List.of("Хвастовство")),
            new VoiceProfile(pace, List.of("Оборот"), List.of(), List.of()),
            new SessionState("Решимость", List.of("Крючок"))
        );
    }

    private static List<LoreEntry> lore(int count, String content) {
        List<LoreEntry> entries = new ArrayList<>();
        OffsetDateTime now = OffsetDateTime.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < count; i++) {
            entries.add(new LoreEntry(
                UUID.randomUUID(),
                CAMPAIGN,
                LoreEntryType.LOCATION,
                "Заметка " + i,
                content,
                List.of(),
                true,
                1,
                now,
                now.plusSeconds(i)
            ));
        }
        return entries;
    }
}
