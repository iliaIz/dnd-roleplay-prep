import { useQueryClient } from '@tanstack/react-query';
import { Sparkles } from 'lucide-react';
import { useState } from 'react';
import { useAnswerBlitz, useListPrepSessions, useStartBlitz } from '@/api/generated/endpoints';
import { getListPrepSessionsQueryKey } from '@/api/generated/endpoints/prep/prep';
import type { PrepSession } from '@/api/generated/models';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import {
  aiErrorMessage,
  MAX_BLITZ_ANSWER_LENGTH,
  SESSION_STATUS_LABELS,
  withStableKeys,
} from './prep-utils';

const sessionsParams = { page: 0, size: 20 };

export function BlitzSection({
  campaignId,
  characterId,
}: {
  campaignId: string;
  characterId: string;
}) {
  const queryClient = useQueryClient();
  const [override, setOverride] = useState<PrepSession | null>(null);
  const [answer, setAnswer] = useState('');

  const sessionsQuery = useListPrepSessions(campaignId, characterId, sessionsParams);
  const sessions = sessionsQuery.data?.status === 200 ? sessionsQuery.data.data.items : [];
  const latestBlitz = sessions.find((session) => session.mode === 'BLITZ');
  const session = override ?? latestBlitz ?? null;

  const invalidateSessions = () => {
    void queryClient.invalidateQueries({
      queryKey: getListPrepSessionsQueryKey(campaignId, characterId),
    });
  };

  const startBlitz = useStartBlitz({
    mutation: {
      onSuccess: (result) => {
        if (result.status !== 201) return;
        setOverride(result.data);
        invalidateSessions();
      },
    },
  });

  const answerBlitz = useAnswerBlitz({
    mutation: {
      onSuccess: (result) => {
        if (result.status !== 200) return;
        setOverride(result.data);
        setAnswer('');
        invalidateSessions();
      },
    },
  });

  const start = () => {
    startBlitz.mutate({ campaignId, characterId });
  };

  const submitAnswer = () => {
    const content = answer.trim();
    if (!content || !session) return;
    answerBlitz.mutate({
      campaignId,
      characterId,
      sessionId: session.id,
      data: { content },
    });
  };

  const answers = session
    ? session.transcript.turns.filter((turn) => turn.role === 'PLAYER').length
    : 0;
  const active = session?.status === 'ACTIVE';

  return (
    <Card className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="flex items-center gap-2">
          <Sparkles className="size-5 text-[var(--accent-brand)]" aria-hidden="true" />
          <div>
            <h2 id="prep-blitz-heading" className="text-lg font-semibold">
              Блиц-настройка
            </h2>
            <p className="text-sm text-[var(--ink-muted)]">
              Короткие вопросы режиссёра и ответы строго от лица персонажа.
            </p>
          </div>
        </div>
        {!active && (
          <Button onClick={start} disabled={startBlitz.isPending}>
            {startBlitz.isPending ? 'Начинаем…' : session ? 'Начать новый блиц' : 'Начать блиц'}
          </Button>
        )}
      </div>

      {startBlitz.error && (
        <div
          role="alert"
          className="space-y-2 rounded-lg border border-[var(--danger)] p-3 text-sm"
        >
          <p>{aiErrorMessage(startBlitz.error, 'Не удалось начать блиц. Попробуйте ещё раз.')}</p>
          <Button variant="secondary" onClick={start} disabled={startBlitz.isPending}>
            Повторить
          </Button>
        </div>
      )}

      {!session && sessionsQuery.isPending && <p role="status">Загружаем сессии…</p>}

      {!session && !sessionsQuery.isPending && (
        <p className="text-sm text-[var(--ink-muted)]">
          Нажмите «Начать блиц», чтобы получить первый вопрос режиссёра. После 5–7 ответов появятся
          якоря для входа в роль.
        </p>
      )}

      {session && (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-sm">
            <span className="font-medium">Статус: {SESSION_STATUS_LABELS[session.status]}</span>
            <span className="text-[var(--ink-muted)]">Ответов: {answers} из 5–7</span>
          </div>

          <ol aria-label="Диалог блица" className="space-y-3">
            {withStableKeys(session.transcript.turns, (turn) => `${turn.role}:${turn.content}`).map(
              ({ key, item: turn }) => (
                <li key={key} className="rounded-lg border border-[var(--border-subtle)] p-3">
                  <p className="text-xs font-semibold text-[var(--ink-muted)]">
                    {turn.role === 'DIRECTOR' ? 'Режиссёр' : 'Вы'}
                  </p>
                  <p className="text-sm whitespace-pre-line wrap-anywhere">{turn.content}</p>
                </li>
              ),
            )}
          </ol>

          {active && (
            <form
              className="space-y-2"
              onSubmit={(event) => {
                event.preventDefault();
                submitAnswer();
              }}
            >
              <label htmlFor="blitz-answer" className="block text-sm font-medium">
                Ответ персонажа
              </label>
              <textarea
                id="blitz-answer"
                value={answer}
                onChange={(event) => setAnswer(event.target.value)}
                rows={3}
                maxLength={MAX_BLITZ_ANSWER_LENGTH}
                disabled={answerBlitz.isPending}
                className="w-full rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-canvas)] px-3 py-2 text-sm"
                placeholder="Ответьте от лица персонажа…"
              />
              <Button type="submit" disabled={answerBlitz.isPending || !answer.trim()}>
                {answerBlitz.isPending ? 'Отправляем…' : 'Ответить'}
              </Button>
            </form>
          )}

          {answerBlitz.error && (
            <div
              role="alert"
              className="space-y-2 rounded-lg border border-[var(--danger)] p-3 text-sm"
            >
              <p>
                {aiErrorMessage(
                  answerBlitz.error,
                  'Не удалось получить ответ режиссёра. Попробуйте ещё раз.',
                )}
              </p>
              <Button
                variant="secondary"
                onClick={() =>
                  answerBlitz.mutate(
                    answerBlitz.variables ?? {
                      campaignId,
                      characterId,
                      sessionId: session.id,
                      data: { content: answer.trim() },
                    },
                  )
                }
                disabled={answerBlitz.isPending}
              >
                Повторить
              </Button>
            </div>
          )}

          {(session.status === 'COMPLETED' || session.sessionAnchors.anchors.length > 0) && (
            <section aria-labelledby="prep-blitz-anchors-heading" className="space-y-2">
              <h3 id="prep-blitz-anchors-heading" className="text-base font-semibold">
                Якоря сессии
              </h3>
              {session.sessionAnchors.anchors.length === 0 ? (
                <p className="text-sm text-[var(--ink-muted)]">Якоря не сформированы.</p>
              ) : (
                <ul className="list-disc space-y-1 pl-5 text-sm">
                  {withStableKeys(session.sessionAnchors.anchors, (anchor) => anchor).map(
                    ({ key, item: anchor }) => (
                      <li key={key} className="wrap-anywhere">
                        {anchor}
                      </li>
                    ),
                  )}
                </ul>
              )}
            </section>
          )}
        </div>
      )}
    </Card>
  );
}
