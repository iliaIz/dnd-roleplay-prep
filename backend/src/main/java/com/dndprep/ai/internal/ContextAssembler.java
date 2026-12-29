package com.dndprep.ai.internal;

import com.dndprep.campaign.CampaignQuery;
import com.dndprep.campaign.LoreEntry;
import com.dndprep.character.CharacterContextQuery;
import com.dndprep.character.CharacterContextQuery.CharacterContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Deterministically assembles the fixed-budget system context: mode instruction, character
 * identity, voice profile, session state and pinned lore notes.
 */
@Component
public class ContextAssembler {

    public static final int MAX_TOKENS = 1500;
    public static final int MAX_CHARS = MAX_TOKENS * 3;
    public static final int MAX_PINNED_NOTES = 5;

    private static final int INSTRUCTION_CAP = 1200;
    private static final int CORE_CAP = 800;
    private static final int VOICE_CAP = 500;
    private static final int SESSION_CAP = 400;

    private final CharacterContextQuery characterContext;
    private final CampaignQuery campaigns;

    public ContextAssembler(CharacterContextQuery characterContext, CampaignQuery campaigns) {
        this.characterContext = characterContext;
        this.campaigns = campaigns;
    }

    public AssembledContext assemble(UUID ownerId, UUID campaignId, UUID characterId, String modeInstruction) {
        CharacterContext character = characterContext.load(ownerId, campaignId, characterId);
        CampaignQuery.Snapshot snapshot = campaigns.withPinnedLore(ownerId, campaignId);
        return assemble(modeInstruction, character, snapshot.pinnedLore());
    }

    public AssembledContext assemble(
        String modeInstruction,
        CharacterContext character,
        List<LoreEntry> pinnedLore
    ) {
        String base = String.join("\n\n",
            section("Инструкция режима", modeInstruction == null ? "" : modeInstruction, INSTRUCTION_CAP),
            section("Core Identity", coreIdentity(character.coreIdentity()), CORE_CAP),
            section("Voice Profile", voiceProfile(character.voiceProfile()), VOICE_CAP),
            section("Session State", sessionState(character.sessionState()), SESSION_CAP)
        );

        List<LoreEntry> allPinned = pinnedLore == null ? List.of() : pinnedLore;
        List<LoreEntry> selected = new ArrayList<>(allPinned.subList(0, Math.min(MAX_PINNED_NOTES, allPinned.size())));

        int noteCount = selected.size();
        if (noteCount == 0) {
            return finish(base, List.of());
        }

        long fixed = fixedLength(base, selected);
        int remaining = (int) Math.max(0, MAX_CHARS - fixed);
        int share = remaining / noteCount;
        int remainder = remaining % noteCount;

        List<String> notes = new ArrayList<>(noteCount);
        List<UUID> attachedIds = new ArrayList<>(noteCount);
        for (int i = 0; i < noteCount; i++) {
            LoreEntry lore = selected.get(i);
            int budget = share + (i < remainder ? 1 : 0);
            String header = "### Lore: " + lore.title();
            String content = truncate(lore.content() == null ? "" : lore.content(), budget);
            notes.add(content.isEmpty() ? header : header + "\n" + content);
            attachedIds.add(lore.id());
        }
        String loreBlock = String.join("\n\n", notes);
        return finish(base + "\n\n" + loreBlock, attachedIds);
    }

    private static AssembledContext finish(String text, List<UUID> attachedIds) {
        int tokens = (text.length() + 2) / 3;
        return new AssembledContext(text, List.copyOf(attachedIds), tokens);
    }

    private static long fixedLength(String base, List<LoreEntry> selected) {
        if (selected.isEmpty()) {
            return base.length();
        }
        long fixed = base.length() + 2L * selected.size();
        for (LoreEntry lore : selected) {
            // Header, newline and at least one character of note content.
            fixed += "### Lore: ".length() + lore.title().length() + 2L;
        }
        return fixed;
    }

    private static String section(String title, String body, int cap) {
        String prefix = "### " + title + "\n";
        int bodyBudget = Math.max(0, cap - prefix.length());
        return prefix + truncate(body, bodyBudget);
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.isEmpty() || maxChars <= 0) {
            return "";
        }
        if (value.length() <= maxChars) {
            return value;
        }
        if (maxChars == 1) {
            return "…";
        }
        return value.substring(0, maxChars - 1) + "…";
    }

    private static String coreIdentity(CharacterContextQuery.CoreIdentity core) {
        return String.join("\n",
            "Цель: " + nullToEmpty(core.goal()),
            "Рана/конфликт: " + nullToEmpty(core.wound()),
            "Принципы: " + join(core.principles()),
            "Страхи: " + join(core.fears()),
            "Антипаттерны: " + join(core.antiPatterns())
        );
    }

    private static String voiceProfile(CharacterContextQuery.VoiceProfile voice) {
        return String.join("\n",
            "Темп речи: " + nullToEmpty(voice.pace()),
            "Любимые обороты: " + join(voice.favoritePhrases()),
            "Слова-паразиты: " + join(voice.verbalTics()),
            "Телесные привычки: " + join(voice.physicalHabits())
        );
    }

    private static String sessionState(CharacterContextQuery.SessionState state) {
        return String.join("\n",
            "Эмоциональный настрой: " + nullToEmpty(state.emotionalTone()),
            "Актуальные крючки: " + join(state.activeHooks())
        );
    }

    private static String join(List<String> values) {
        return values == null || values.isEmpty() ? "—" : String.join("; ", values);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public record AssembledContext(String text, List<UUID> attachedLoreIds, int estimatedTokens) {}
}
