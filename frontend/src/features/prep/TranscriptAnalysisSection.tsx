import { useQueryClient } from '@tanstack/react-query';
import { MessageSquareText } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import {
  useAnalyzePrepSession,
  useCreateLiveScene,
  useGetPrepSession,
  useListPrepSessions,
  useReplaceTranscript,
} from '@/api/generated/endpoints';
import { getGetCheatSheetQueryKey } from '@/api/generated/endpoints/cheat-sheet/cheat-sheet';
import {
  getListChallengesQueryKey,
  getListPrepSessionsQueryKey,
} from '@/api/generated/endpoints/prep/prep';
import type { CoachFeedback, PrepSession } from '@/api/generated/models';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import {
  aiErrorMessage,
  formatTranscript,
  MAX_TRANSCRIPT_TURNS,
  parseTranscript,
  SESSION_STATUS_LABELS,
  withStableKeys,
} from './prep-utils';

const sessionsParams = { page: 0, size: 20 };

export function TranscriptAnalysisSection({
  campaignId,
  characterId,
}: {
  campaignId: string;
  characterId: string;
}) {
  const queryClient = useQueryClient();
  const [override, setOverride] = useState<PrepSession | null>(null);
  const [startingNew, setStartingNew] = useState(false);
  const [draft, setDraft] = useState<string | null>(null);
  const [parseErrors, setParseErrors] = useState<string[]>([]);
  const [savedNotice, setSavedNotice] = useState(false);

  const sessionsQuery = useListPrepSessions(campaignId, characterId, sessionsParams);
  const sessions = sessionsQuery.data?.status === 200 ? sessionsQuery.data.data.items : [];
  const latestLive = sessions.find((session) => session.mode === 'LIVE_SCENE');
  const session = startingNew && !override ? undefined : (override ?? latestLive);

  const pollingId = session?.status === 'ANALYZING' ? session.id : undefined;
  const pollQuery = useGetPrepSession(campaignId, characterId, pollingId ?? '', {
    query: {
      enabled: Boolean(pollingId),
      refetchInterval: (query) => {
        const data = query.state.data;
        if (data?.status === 200 && data.data.status === 'ANALYZING') return 1000;
        return false;
      },
    },
  });
  const polled = pollingId && pollQuery.data?.status === 200 ? pollQuery.data.data : undefined;
  const display = polled ?? session;

  const invalidateLists = () => {
    void queryClient.invalidateQueries({
      queryKey: getListPrepSessionsQueryKey(campaignId, characterId),
    });
    void queryClient.invalidateQueries({
      queryKey: getListChallengesQueryKey(campaignId, characterId),
    });
    void queryClient.invalidateQueries({
      queryKey: getGetCheatSheetQueryKey(campaignId, characterId),
    });
  };

  const terminalKeyRef = useRef<string | null>(null);
  useEffect(() => {
    if (polled && (polled.status === 'COMPLETED' || polled.status === 'FAILED')) {
      const key = `${polled.id}:${polled.status}`;
      if (terminalKeyRef.current !== key) {
        terminalKeyRef.current = key;
        invalidateLists();
      }
    }
  });

  const createLiveScene = useCreateLiveScene({
    mutation: {
      onSuccess: (result) => {
        if (result.status !== 201) return;
        setOverride(result.data);
        setStartingNew(false);
        setDraft(null);
        setSavedNotice(true);
        setParseErrors([]);
        invalidateLists();
      },
    },
  });

  const replaceTranscript = useReplaceTranscript({
    mutation: {
      onSuccess: (result) => {
        if (result.status !== 200) return;
        setOverride(result.data);
        setDraft(null);
        setSavedNotice(true);
        setParseErrors([]);
        invalidateLists();
      },
    },
  });

  const analyze = useAnalyzePrepSession({
    mutation: {
      onSuccess: (result) => {
        if (result.status !== 202) return;
        setOverride(result.data);
        terminalKeyRef.current = null;
        invalidateLists();
      },
    },
  });

  const editable = !session || session.status === 'ACTIVE';
  const textValue = draft ?? (session ? formatTranscript(session.transcript.turns) : '');
  const dirty =
    session !== undefined &&
    draft !== null &&
    draft.trim() !== formatTranscript(session.transcript.turns).trim();

  const save = () => {
    setSavedNotice(false);
    const parsed = parseTranscript(textValue);
    setParseErrors(parsed.errors);
    if (parsed.errors.length > 0) return;
    const data = { turns: parsed.turns };
    if (session && session.status === 'ACTIVE' && !startingNew) {
      replaceTranscript.mutate({ campaignId, characterId, sessionId: session.id, data });
    } else {
      createLiveScene.mutate({ campaignId, characterId, data });
    }
  };

  const startNewScene = () => {
    setOverride(null);
    setStartingNew(true);
    setDraft('');
    setParseErrors([]);
    setSavedNotice(false);
    analyze.reset();
  };

  const startAnalysis = () => {
    if (!session) return;
    analyze.mutate({ campaignId, characterId, sessionId: session.id });
  };

  const saving = createLiveScene.isPending || replaceTranscript.isPending;
  const canAnalyze =
    Boolean(session) &&
    session?.status !== 'ANALYZING' &&
    session?.status !== 'COMPLETED' &&
    (session?.transcript.turns.length ?? 0) > 0 &&
    !dirty;

  const saveError = createLiveScene.error ?? replaceTranscript.error;

  return (
    <Card className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="flex items-center gap-2">
          <MessageSquareText className="size-5 text-[var(--accent-brand)]" aria-hidden="true" />
          <div>
            <h2 id="prep-transcript-heading" className="text-lg font-semibold">
              Разбор транскрипта
            </h2>
            <p className="text-sm text-[var(--ink-muted)]">
              Вставьте реплики сыгранной сцены и получите разбор от режиссёра с дословными цитатами.
            </p>
          </div>
        </div>
        {(display?.status === 'COMPLETED' || display?.status === 'FAILED') && (
          <Button variant="secondary" onClick={startNewScene}>
            Новая сцена
          </Button>
        )}
      </div>

      {!display && sessionsQuery.isPending && <p role="status">Загружаем сцены…</p>}

      {editable && (
        <div className="space-y-2">
          <label htmlFor="prep-transcript" className="block text-sm font-medium">
            Транскрипт сцены
          </label>
          <p id="prep-transcript-hint" className="text-xs text-[var(--ink-muted)]">
            Каждая реплика начинается с «Игрок:» или «Директор:». Строки без префикса продолжают
            предыдущую реплику. До {MAX_TRANSCRIPT_TURNS} реплик.
          </p>
          <textarea
            id="prep-transcript"
            aria-describedby="prep-transcript-hint"
            value={textValue}
            onChange={(event) => {
              setDraft(event.target.value);
              setParseErrors([]);
              setSavedNotice(false);
            }}
            rows={8}
            disabled={saving}
            className="w-full rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-canvas)] px-3 py-2 text-sm"
            placeholder={'Игрок: Я не отдам тебе карту.\nДиректор: Тогда говори с клинком.'}
          />
          <div className="flex flex-wrap items-center gap-3">
            <Button onClick={save} disabled={saving || !textValue.trim()}>
              {saving ? 'Сохраняем…' : 'Сохранить транскрипт'}
            </Button>
            {savedNotice && (
              <p role="status" className="text-sm text-[var(--success)]">
                Транскрипт сохранён
              </p>
            )}
          </div>
          {parseErrors.length > 0 && (
            <div role="alert" className="space-y-1 text-sm text-[var(--danger)]">
              <p>Проверьте формат транскрипта:</p>
              <ul className="list-disc space-y-1 pl-5">
                {parseErrors.map((error) => (
                  <li key={error}>{error}</li>
                ))}
              </ul>
            </div>
          )}
          {saveError && (
            <div
              role="alert"
              className="space-y-2 rounded-lg border border-[var(--danger)] p-3 text-sm"
            >
              <p>
                {aiErrorMessage(saveError, 'Не удалось сохранить транскрипт. Попробуйте ещё раз.')}
              </p>
              <Button variant="secondary" onClick={save} disabled={saving}>
                Повторить
              </Button>
            </div>
          )}
        </div>
      )}

      {!editable && display && (
        <section aria-labelledby="prep-transcript-saved-heading" className="space-y-2">
          <h3 id="prep-transcript-saved-heading" className="text-base font-semibold">
            Транскрипт сцены
          </h3>
          <ol aria-label="Реплики сцены" className="space-y-3">
            {withStableKeys(display.transcript.turns, (turn) => `${turn.role}:${turn.content}`).map(
              ({ key, item: turn }) => (
                <li key={key} className="rounded-lg border border-[var(--border-subtle)] p-3">
                  <p className="text-xs font-semibold text-[var(--ink-muted)]">
                    {turn.role === 'PLAYER' ? 'Игрок' : 'Директор'}
                  </p>
                  <p className="text-sm whitespace-pre-line wrap-anywhere">{turn.content}</p>
                </li>
              ),
            )}
          </ol>
        </section>
      )}

      {display && (
        <div className="space-y-3 rounded-lg border border-[var(--border-subtle)] p-3">
          <div className="flex flex-wrap items-center gap-3 text-sm">
            <span className="font-medium">Статус: {SESSION_STATUS_LABELS[display.status]}</span>
            {dirty && (
              <span className="text-[var(--ink-muted)]">
                Сохраните изменения транскрипта перед разбором.
              </span>
            )}
          </div>

          {display.status === 'ANALYZING' && <p role="status">Идёт разбор транскрипта…</p>}

          {display.status === 'FAILED' && (
            <p role="alert" className="text-sm text-[var(--danger)]">
              Не удалось разобрать транскрипт. Проверьте реплики и попробуйте ещё раз.
            </p>
          )}

          {canAnalyze && (
            <Button onClick={startAnalysis} disabled={analyze.isPending}>
              {analyze.isPending
                ? 'Запускаем разбор…'
                : display.status === 'FAILED'
                  ? 'Повторить разбор'
                  : 'Запустить разбор'}
            </Button>
          )}

          {analyze.error && (
            <div
              role="alert"
              className="space-y-2 rounded-lg border border-[var(--danger)] p-3 text-sm"
            >
              <p>
                {aiErrorMessage(analyze.error, 'Не удалось запустить разбор. Попробуйте ещё раз.')}
              </p>
              <Button
                variant="secondary"
                onClick={() =>
                  analyze.mutate(
                    analyze.variables ?? { campaignId, characterId, sessionId: display.id },
                  )
                }
                disabled={analyze.isPending}
              >
                Повторить
              </Button>
            </div>
          )}
        </div>
      )}

      {display?.coachFeedback && display.status === 'COMPLETED' && (
        <FeedbackView feedback={display.coachFeedback} />
      )}

      {!display && !sessionsQuery.isPending && (
        <p className="text-sm text-[var(--ink-muted)]">
          Сцен пока нет. Вставьте реплики в формате «Игрок: …» / «Директор: …» и сохраните
          транскрипт, чтобы запустить разбор.
        </p>
      )}
    </Card>
  );
}

export function FeedbackView({ feedback }: { feedback: CoachFeedback }) {
  return (
    <div className="space-y-5">
      <section aria-labelledby="feedback-hits-heading" className="space-y-2">
        <h3 id="feedback-hits-heading" className="text-base font-semibold">
          Подтверждённые черты
        </h3>
        {feedback.inCharacterHits.length === 0 ? (
          <p className="text-sm text-[var(--ink-muted)]">Подтверждённых черт нет.</p>
        ) : (
          <ul className="space-y-3">
            {withStableKeys(feedback.inCharacterHits, (hit) => `${hit.quote}:${hit.trait}`).map(
              ({ key, item: hit }) => (
                <li
                  key={key}
                  className="space-y-1 rounded-lg border border-[var(--border-subtle)] p-3"
                >
                  <blockquote className="border-l-2 border-[var(--accent-brand)] pl-2 text-sm italic wrap-anywhere">
                    «{hit.quote}»
                  </blockquote>
                  <p className="text-xs text-[var(--ink-muted)]">Черта: {hit.trait}</p>
                  <p className="text-sm wrap-anywhere">{hit.explanation}</p>
                </li>
              ),
            )}
          </ul>
        )}
      </section>

      <section aria-labelledby="feedback-breaks-heading" className="space-y-2">
        <h3 id="feedback-breaks-heading" className="text-base font-semibold">
          Нарушения персонажа
        </h3>
        {feedback.outOfCharacterBreaks.length === 0 ? (
          <p className="text-sm text-[var(--ink-muted)]">Нарушений не найдено.</p>
        ) : (
          <ul className="space-y-3">
            {withStableKeys(
              feedback.outOfCharacterBreaks,
              (item) => `${item.quote}:${item.violatedRule}`,
            ).map(({ key, item }) => (
              <li
                key={key}
                className="space-y-1 rounded-lg border border-[var(--border-subtle)] p-3"
              >
                <blockquote className="border-l-2 border-[var(--danger)] pl-2 text-sm italic wrap-anywhere">
                  «{item.quote}»
                </blockquote>
                <p className="text-xs text-[var(--ink-muted)]">
                  Нарушенное правило: {item.violatedRule}
                </p>
                <p className="text-sm wrap-anywhere">
                  Альтернативная реплика: «{item.alternativeLine}»
                </p>
                <p className="text-sm wrap-anywhere">{item.explanation}</p>
              </li>
            ))}
          </ul>
        )}
      </section>

      <section aria-labelledby="feedback-state-heading" className="space-y-2">
        <h3 id="feedback-state-heading" className="text-base font-semibold">
          Предложения по состоянию
        </h3>
        <p className="text-sm">
          Эмоциональный тон:{' '}
          {feedback.suggestedStateUpdates.emotionalTone.trim()
            ? feedback.suggestedStateUpdates.emotionalTone
            : 'без изменений'}
        </p>
        {feedback.suggestedStateUpdates.activeHooks.length > 0 && (
          <ul className="list-disc space-y-1 pl-5 text-sm">
            {withStableKeys(feedback.suggestedStateUpdates.activeHooks, (hook) => hook).map(
              ({ key, item: hook }) => (
                <li key={key} className="wrap-anywhere">
                  {hook}
                </li>
              ),
            )}
          </ul>
        )}
      </section>

      <section aria-labelledby="feedback-challenges-heading" className="space-y-2">
        <h3 id="feedback-challenges-heading" className="text-base font-semibold">
          Новые задачки
        </h3>
        {feedback.newChallenges.length === 0 ? (
          <p className="text-sm text-[var(--ink-muted)]">Новых задачек нет.</p>
        ) : (
          <ul className="space-y-2">
            {withStableKeys(
              feedback.newChallenges,
              (challenge) => `${challenge.title}:${challenge.triggerCue}`,
            ).map(({ key, item: challenge }) => (
              <li key={key} className="rounded-lg border border-[var(--border-subtle)] p-3">
                <p className="text-sm font-semibold wrap-anywhere">{challenge.title}</p>
                <p className="text-sm text-[var(--ink-muted)] wrap-anywhere">
                  {challenge.triggerCue}
                </p>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
