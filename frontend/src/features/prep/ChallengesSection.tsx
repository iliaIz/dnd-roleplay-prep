import { useQueryClient } from '@tanstack/react-query';
import { Target } from 'lucide-react';
import { useState } from 'react';
import {
  useGenerateChallenges,
  useListChallenges,
  useUpdateChallengeStatus,
} from '@/api/generated/endpoints';
import { getGetCheatSheetQueryKey } from '@/api/generated/endpoints/cheat-sheet/cheat-sheet';
import {
  getListChallengesQueryKey,
  getListPrepSessionsQueryKey,
} from '@/api/generated/endpoints/prep/prep';
import type { ListChallengesParams, RoleplayChallengeStatus } from '@/api/generated/models';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { aiErrorMessage, CHALLENGE_STATUS_LABELS } from './prep-utils';

const PAGE_SIZE = 20;
const STATUSES: RoleplayChallengeStatus[] = ['ACTIVE', 'COMPLETED', 'SKIPPED'];

export function ChallengesSection({
  campaignId,
  characterId,
}: {
  campaignId: string;
  characterId: string;
}) {
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);
  const params: ListChallengesParams = { page, size: PAGE_SIZE };
  const query = useListChallenges(campaignId, characterId, params);
  const result = query.data?.status === 200 ? query.data.data : undefined;
  const challenges = result?.items ?? [];

  const invalidate = () => {
    void queryClient.invalidateQueries({
      queryKey: getListChallengesQueryKey(campaignId, characterId),
    });
    void queryClient.invalidateQueries({
      queryKey: getListPrepSessionsQueryKey(campaignId, characterId),
    });
    void queryClient.invalidateQueries({
      queryKey: getGetCheatSheetQueryKey(campaignId, characterId),
    });
  };

  const generate = useGenerateChallenges({
    mutation: {
      onSuccess: (response) => {
        if (response.status !== 201) return;
        setPage(0);
        invalidate();
      },
    },
  });

  const updateStatus = useUpdateChallengeStatus({
    mutation: {
      onSuccess: () => {
        invalidate();
      },
    },
  });

  const generateChallenges = () => {
    generate.mutate({ campaignId, characterId });
  };

  return (
    <Card className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="flex items-center gap-2">
          <Target className="size-5 text-[var(--accent-brand)]" aria-hidden="true" />
          <div>
            <h2 id="prep-challenges-heading" className="text-lg font-semibold">
              Задачки на отыгрыш
            </h2>
            <p className="text-sm text-[var(--ink-muted)]">
              Микро-цели на ближайшую сессию за столом.
            </p>
          </div>
        </div>
        <Button onClick={generateChallenges} disabled={generate.isPending}>
          {generate.isPending ? 'Генерируем…' : 'Сгенерировать задачки'}
        </Button>
      </div>

      {generate.error && (
        <div
          role="alert"
          className="space-y-2 rounded-lg border border-[var(--danger)] p-3 text-sm"
        >
          <p>
            {aiErrorMessage(
              generate.error,
              'Не удалось сгенерировать задачки. Попробуйте ещё раз.',
            )}
          </p>
          <Button variant="secondary" onClick={generateChallenges} disabled={generate.isPending}>
            Повторить
          </Button>
        </div>
      )}

      {updateStatus.error && (
        <p role="alert" className="text-sm text-[var(--danger)]">
          {aiErrorMessage(updateStatus.error, 'Не удалось обновить статус задачки.')}
        </p>
      )}

      {query.isPending ? (
        <p role="status">Загружаем задачки…</p>
      ) : query.isError || !result ? (
        <div role="alert" className="space-y-2">
          <p>Не удалось загрузить задачки.</p>
          <Button variant="secondary" onClick={() => query.refetch()}>
            Повторить
          </Button>
        </div>
      ) : challenges.length === 0 ? (
        <p className="text-sm text-[var(--ink-muted)]">
          Задачек пока нет. Сгенерируйте их здесь или разберите сцену в разделе «Разбор
          транскрипта».
        </p>
      ) : (
        <>
          <ul aria-label="Список задачек" className="space-y-3">
            {challenges.map((challenge) => {
              const saving =
                updateStatus.isPending && updateStatus.variables?.challengeId === challenge.id;
              return (
                <li key={challenge.id}>
                  <article className="space-y-2 rounded-lg border border-[var(--border-subtle)] p-4">
                    <div className="flex flex-wrap items-start justify-between gap-3">
                      <div className="min-w-0 space-y-1">
                        <h3 className="font-semibold wrap-anywhere">{challenge.title}</h3>
                        <p className="text-sm text-[var(--ink-muted)] wrap-anywhere">
                          {challenge.triggerCue}
                        </p>
                      </div>
                      <span className="rounded-md border border-[var(--border-subtle)] px-2 py-0.5 text-xs font-medium text-[var(--ink-muted)]">
                        {CHALLENGE_STATUS_LABELS[challenge.status]}
                      </span>
                    </div>
                    <label className="flex flex-wrap items-center gap-2 text-sm">
                      <span>Статус:</span>
                      <select
                        aria-label={`Статус задачки «${challenge.title}»`}
                        value={challenge.status}
                        disabled={saving}
                        onChange={(event) =>
                          updateStatus.mutate({
                            campaignId,
                            characterId,
                            challengeId: challenge.id,
                            data: {
                              status: event.target.value as RoleplayChallengeStatus,
                            },
                          })
                        }
                        className="rounded-md border border-[var(--border-subtle)] bg-[var(--surface-canvas)] px-2 py-1 text-sm"
                      >
                        {STATUSES.map((status) => (
                          <option key={status} value={status}>
                            {CHALLENGE_STATUS_LABELS[status]}
                          </option>
                        ))}
                      </select>
                    </label>
                  </article>
                </li>
              );
            })}
          </ul>
          {result.total > PAGE_SIZE && (
            <div className="flex items-center justify-between gap-3">
              <Button
                variant="secondary"
                onClick={() => setPage((current) => Math.max(0, current - 1))}
                disabled={page === 0}
              >
                Назад
              </Button>
              <span className="text-sm text-[var(--ink-muted)]">
                Страница {page + 1} из {Math.ceil(result.total / PAGE_SIZE)}
              </span>
              <Button
                variant="secondary"
                onClick={() => setPage((current) => current + 1)}
                disabled={(page + 1) * PAGE_SIZE >= result.total}
              >
                Вперёд
              </Button>
            </div>
          )}
        </>
      )}
    </Card>
  );
}
