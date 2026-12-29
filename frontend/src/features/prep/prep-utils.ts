import type {
  PrepSessionStatus,
  RoleplayChallengeStatus,
  TranscriptTurn,
  TranscriptTurnRequest,
} from '@/api/generated/models';
import { ApiError } from '@/api/http-client';

export const MAX_TRANSCRIPT_TURNS = 200;
export const MAX_TRANSCRIPT_TURN_LENGTH = 4000;
export const MAX_BLITZ_ANSWER_LENGTH = 2000;

export const TURN_ROLE_LABELS: Record<TranscriptTurnRequest['role'], string> = {
  PLAYER: 'Игрок',
  DIRECTOR: 'Директор',
};

export const CHALLENGE_STATUS_LABELS: Record<RoleplayChallengeStatus, string> = {
  ACTIVE: 'Активна',
  COMPLETED: 'Выполнена',
  SKIPPED: 'Пропущена',
};

export const SESSION_STATUS_LABELS: Record<PrepSessionStatus, string> = {
  ACTIVE: 'Активна',
  PAUSED: 'На паузе',
  ANALYZING: 'Идёт разбор',
  COMPLETED: 'Завершена',
  FAILED: 'Ошибка разбора',
};

export interface ParsedTranscript {
  turns: TranscriptTurnRequest[];
  errors: string[];
}

const ROLE_PREFIX = /^\s*(игрок|директор|player|director)\s*:\s*(.*)$/i;

/**
 * Parses lines like «Игрок: реплика» / «Директор: реплика». Lines without a prefix
 * continue the previous turn, so multi-line phrases keep their text.
 */
export function parseTranscript(raw: string): ParsedTranscript {
  const errors: string[] = [];
  const turns: TranscriptTurnRequest[] = [];
  const lines = raw.split(/\r?\n/);

  lines.forEach((line, index) => {
    const lineNumber = index + 1;
    if (!line.trim()) return;
    const match = ROLE_PREFIX.exec(line);
    if (match) {
      const roleWord = (match[1] ?? '').toLowerCase();
      const role: TranscriptTurnRequest['role'] =
        roleWord === 'игрок' || roleWord === 'player' ? 'PLAYER' : 'DIRECTOR';
      turns.push({ role, content: match[2] ?? '' });
      return;
    }
    if (turns.length === 0) {
      errors.push(`Строка ${lineNumber}: начните реплику с «Игрок:» или «Директор:».`);
      return;
    }
    const previous = turns[turns.length - 1];
    if (previous) {
      previous.content = `${previous.content}\n${line}`;
    }
  });

  const normalized: TranscriptTurnRequest[] = [];
  turns.forEach((turn, index) => {
    const content = turn.content.trim();
    if (!content) {
      errors.push(`Реплика ${index + 1}: добавьте текст после роли.`);
      return;
    }
    if (content.length > MAX_TRANSCRIPT_TURN_LENGTH) {
      errors.push(`Реплика ${index + 1}: не более ${MAX_TRANSCRIPT_TURN_LENGTH} символов.`);
      return;
    }
    normalized.push({ role: turn.role, content });
  });

  if (errors.length === 0 && normalized.length === 0) {
    errors.push('Добавьте хотя бы одну реплику в формате «Игрок: …» или «Директор: …».');
  }
  if (normalized.length > MAX_TRANSCRIPT_TURNS) {
    errors.push(`Не более ${MAX_TRANSCRIPT_TURNS} реплик в одной сцене.`);
  }

  return { turns: normalized, errors };
}

export function withStableKeys<T>(
  items: readonly T[],
  keyOf: (item: T) => string,
): Array<{ key: string; item: T }> {
  const counts = new Map<string, number>();
  return items.map((item) => {
    const base = keyOf(item);
    const occurrence = counts.get(base) ?? 0;
    counts.set(base, occurrence + 1);
    return { key: `${base}#${occurrence}`, item };
  });
}

export function formatTranscript(
  turns: readonly Pick<TranscriptTurn, 'role' | 'content'>[],
): string {
  return turns.map((turn) => `${TURN_ROLE_LABELS[turn.role]}: ${turn.content}`).join('\n');
}

export function aiErrorMessage(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    if (error.status === 503) {
      return 'ИИ сейчас недоступен: не настроен ключ Gemini. Остальные разделы подготовки продолжают работать.';
    }
    if (error.status === 502) {
      return 'ИИ вернул некорректный ответ. Попробуйте ещё раз.';
    }
    if (error.status === 429) {
      return 'Слишком много запросов. Подождите минуту и повторите.';
    }
    if (error.status === 400) {
      return error.problem?.detail ?? 'Проверьте введённые данные.';
    }
    if (error.status === 404) {
      return 'Персонаж или запись не найдены.';
    }
    return error.problem?.detail ?? fallback;
  }
  return fallback;
}
