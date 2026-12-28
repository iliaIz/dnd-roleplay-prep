import { z } from 'zod';
import type {
  Character,
  CharacterCreateRequest,
  CharacterUpdateRequest,
} from '@/api/generated/models';
import {
  CreateCharacterBody,
  createCharacterBodyArchetypeDefault,
  GetCheatSheetParams,
  UpdateCharacterBody,
  updateCharacterBodyArchetypeMax,
  updateCharacterBodyCoreIdentityAntiPatternsItemMax,
  updateCharacterBodyCoreIdentityAntiPatternsMax,
  updateCharacterBodyCoreIdentityFearsItemMax,
  updateCharacterBodyCoreIdentityFearsMax,
  updateCharacterBodyCoreIdentityGoalMax,
  updateCharacterBodyCoreIdentityPrinciplesItemMax,
  updateCharacterBodyCoreIdentityPrinciplesMax,
  updateCharacterBodyCoreIdentityWoundMax,
  updateCharacterBodyNameMax,
  updateCharacterBodyNameMin,
  updateCharacterBodySessionStateActiveHooksItemMax,
  updateCharacterBodySessionStateActiveHooksMax,
  updateCharacterBodySessionStateEmotionalToneMax,
  updateCharacterBodyVoiceProfileFavoritePhrasesItemMax,
  updateCharacterBodyVoiceProfileFavoritePhrasesMax,
  updateCharacterBodyVoiceProfilePaceMax,
  updateCharacterBodyVoiceProfilePhysicalHabitsItemMax,
  updateCharacterBodyVoiceProfilePhysicalHabitsMax,
  updateCharacterBodyVoiceProfileVerbalTicsItemMax,
  updateCharacterBodyVoiceProfileVerbalTicsMax,
} from '@/api/generated/zod/index.zod';

const maxMessage = (max: number) => `Не более ${max} символов.`;

function listSchema(maxItems: number, itemMax: number) {
  return z
    .array(z.string().max(itemMax, maxMessage(itemMax)))
    .max(maxItems, `Не более ${maxItems} строк.`);
}

export const characterSchema = UpdateCharacterBody.extend({
  name: z
    .string()
    .trim()
    .min(updateCharacterBodyNameMin, 'Введите имя персонажа.')
    .max(updateCharacterBodyNameMax, maxMessage(updateCharacterBodyNameMax)),
  archetype: z
    .string()
    .max(updateCharacterBodyArchetypeMax, maxMessage(updateCharacterBodyArchetypeMax)),
  coreIdentity: UpdateCharacterBody.shape.coreIdentity.extend({
    goal: z
      .string()
      .max(
        updateCharacterBodyCoreIdentityGoalMax,
        maxMessage(updateCharacterBodyCoreIdentityGoalMax),
      ),
    wound: z
      .string()
      .max(
        updateCharacterBodyCoreIdentityWoundMax,
        maxMessage(updateCharacterBodyCoreIdentityWoundMax),
      ),
    principles: listSchema(
      updateCharacterBodyCoreIdentityPrinciplesMax,
      updateCharacterBodyCoreIdentityPrinciplesItemMax,
    ),
    fears: listSchema(
      updateCharacterBodyCoreIdentityFearsMax,
      updateCharacterBodyCoreIdentityFearsItemMax,
    ),
    antiPatterns: listSchema(
      updateCharacterBodyCoreIdentityAntiPatternsMax,
      updateCharacterBodyCoreIdentityAntiPatternsItemMax,
    ),
  }),
  voiceProfile: UpdateCharacterBody.shape.voiceProfile.extend({
    pace: z
      .string()
      .max(
        updateCharacterBodyVoiceProfilePaceMax,
        maxMessage(updateCharacterBodyVoiceProfilePaceMax),
      ),
    favoritePhrases: listSchema(
      updateCharacterBodyVoiceProfileFavoritePhrasesMax,
      updateCharacterBodyVoiceProfileFavoritePhrasesItemMax,
    ),
    verbalTics: listSchema(
      updateCharacterBodyVoiceProfileVerbalTicsMax,
      updateCharacterBodyVoiceProfileVerbalTicsItemMax,
    ),
    physicalHabits: listSchema(
      updateCharacterBodyVoiceProfilePhysicalHabitsMax,
      updateCharacterBodyVoiceProfilePhysicalHabitsItemMax,
    ),
  }),
  sessionState: UpdateCharacterBody.shape.sessionState.extend({
    emotionalTone: z
      .string()
      .max(
        updateCharacterBodySessionStateEmotionalToneMax,
        maxMessage(updateCharacterBodySessionStateEmotionalToneMax),
      ),
    activeHooks: listSchema(
      updateCharacterBodySessionStateActiveHooksMax,
      updateCharacterBodySessionStateActiveHooksItemMax,
    ),
  }),
});

export type CharacterFormValues = z.infer<typeof characterSchema>;

export type StringListPath =
  | 'coreIdentity.principles'
  | 'coreIdentity.fears'
  | 'coreIdentity.antiPatterns'
  | 'voiceProfile.favoritePhrases'
  | 'voiceProfile.verbalTics'
  | 'voiceProfile.physicalHabits'
  | 'sessionState.activeHooks';

export const stringListPaths: readonly StringListPath[] = [
  'coreIdentity.principles',
  'coreIdentity.fears',
  'coreIdentity.antiPatterns',
  'voiceProfile.favoritePhrases',
  'voiceProfile.verbalTics',
  'voiceProfile.physicalHabits',
  'sessionState.activeHooks',
];

/** Trims every row and drops blank rows: the backend stores only non-empty strings. */
export function normalizeCharacterList(values: readonly string[]): string[] {
  return values.map((value) => value.trim()).filter((value) => value.length > 0);
}

export function newCharacterDraft(): CharacterCreateRequest {
  return CreateCharacterBody.parse({
    name: 'Новый персонаж',
    archetype: createCharacterBodyArchetypeDefault,
    coreIdentity: {
      schemaVersion: 1,
      goal: '',
      wound: '',
      principles: [],
      fears: [],
      antiPatterns: [],
    },
    voiceProfile: {
      schemaVersion: 1,
      pace: '',
      favoritePhrases: [],
      verbalTics: [],
      physicalHabits: [],
    },
    sessionState: { schemaVersion: 1, emotionalTone: '', activeHooks: [] },
  });
}

export function formValues(character: Character): CharacterFormValues {
  const { name, archetype, coreIdentity, voiceProfile, sessionState, version } = character;
  return {
    name,
    archetype,
    coreIdentity: {
      ...coreIdentity,
      principles: [...coreIdentity.principles],
      fears: [...coreIdentity.fears],
      antiPatterns: [...coreIdentity.antiPatterns],
    },
    voiceProfile: {
      ...voiceProfile,
      favoritePhrases: [...voiceProfile.favoritePhrases],
      verbalTics: [...voiceProfile.verbalTics],
      physicalHabits: [...voiceProfile.physicalHabits],
    },
    sessionState: { ...sessionState, activeHooks: [...sessionState.activeHooks] },
    version,
  };
}

/** Builds the camelCase JSONB wire payload: schemaVersion 1 in each block, blank list rows dropped. */
export function toUpdateCharacterPayload(values: CharacterFormValues): CharacterUpdateRequest {
  const { coreIdentity, voiceProfile, sessionState } = values;
  return UpdateCharacterBody.parse({
    name: values.name.trim(),
    archetype: values.archetype,
    coreIdentity: {
      schemaVersion: coreIdentity.schemaVersion,
      goal: coreIdentity.goal,
      wound: coreIdentity.wound,
      principles: normalizeCharacterList(coreIdentity.principles),
      fears: normalizeCharacterList(coreIdentity.fears),
      antiPatterns: normalizeCharacterList(coreIdentity.antiPatterns),
    },
    voiceProfile: {
      schemaVersion: voiceProfile.schemaVersion,
      pace: voiceProfile.pace,
      favoritePhrases: normalizeCharacterList(voiceProfile.favoritePhrases),
      verbalTics: normalizeCharacterList(voiceProfile.verbalTics),
      physicalHabits: normalizeCharacterList(voiceProfile.physicalHabits),
    },
    sessionState: {
      schemaVersion: sessionState.schemaVersion,
      emotionalTone: sessionState.emotionalTone,
      activeHooks: normalizeCharacterList(sessionState.activeHooks),
    },
    version: values.version,
  });
}

export const LAST_CHARACTER_STORAGE_KEY = 'dndprep:last-character';

export interface LastCharacter {
  campaignId: string;
  characterId: string;
}

/** Remembers the last opened character pair so the home cheat-sheet card can return to it. */
export function rememberLastCharacter(campaignId: string, characterId: string): void {
  if (typeof window === 'undefined') return;
  const parsed = GetCheatSheetParams.safeParse({ campaignId, characterId });
  if (!parsed.success) return;
  try {
    window.localStorage.setItem(LAST_CHARACTER_STORAGE_KEY, JSON.stringify(parsed.data));
  } catch {
    // Storage may be unavailable (private mode, quota); the home card falls back to /campaigns.
  }
}

export function readLastCharacter(): LastCharacter | null {
  if (typeof window === 'undefined') return null;
  try {
    const raw = window.localStorage.getItem(LAST_CHARACTER_STORAGE_KEY);
    if (!raw) return null;
    const parsed = GetCheatSheetParams.safeParse(JSON.parse(raw) as unknown);
    return parsed.success ? parsed.data : null;
  } catch {
    return null;
  }
}

export function formatCharacterDate(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleDateString('ru-RU', { day: 'numeric', month: 'long', year: 'numeric' });
}
