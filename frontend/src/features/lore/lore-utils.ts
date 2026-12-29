import { LoreEntryType } from '@/api/generated/models';

export const LORE_ENTRY_TYPES = [
  LoreEntryType.NPC,
  LoreEntryType.LOCATION,
  LoreEntryType.FACTION,
  LoreEntryType.EVENT,
  LoreEntryType.SECRET,
] as const;

export const LORE_ENTRY_TYPE_LABELS: Record<LoreEntryType, string> = {
  [LoreEntryType.NPC]: 'NPC',
  [LoreEntryType.LOCATION]: 'Локация',
  [LoreEntryType.FACTION]: 'Фракция',
  [LoreEntryType.EVENT]: 'Событие',
  [LoreEntryType.SECRET]: 'Секрет',
};

export const MATCHED_BY_HINTS: Record<string, string> = {
  FTS: 'Совпадение по полнотекстовому поиску',
  TRGM: 'Нечёткое совпадение по названию',
  VECTOR: 'Семантическое сходство',
};

export function normalizeTag(value: string): string {
  return value.trim().toLowerCase();
}

export function normalizeTags(values: readonly string[]): string[] {
  const seen = new Set<string>();
  const normalized: string[] = [];
  for (const value of values) {
    const tag = normalizeTag(value);
    if (!tag || seen.has(tag)) continue;
    seen.add(tag);
    normalized.push(tag);
  }
  return normalized;
}
