import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef } from 'react';
import { useAnalyzePrepSession, useGetPrepSession } from '@/api/generated/endpoints';
import { getGetCheatSheetQueryKey } from '@/api/generated/endpoints/cheat-sheet/cheat-sheet';
import {
  getListChallengesQueryKey,
  getListPrepSessionsQueryKey,
} from '@/api/generated/endpoints/prep/prep';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { aiErrorMessage } from '@/features/prep/prep-utils';
import { FeedbackView } from '@/features/prep/TranscriptAnalysisSection';
import { EMPTY_TRANSCRIPT_MESSAGE } from './voice-utils';

export function VoicePostScene({
  campaignId,
  characterId,
  sessionId,
  onNewScene,
}: {
  campaignId: string;
  characterId: string;
  sessionId: string;
  onNewScene: () => void;
}) {
  const queryClient = useQueryClient();
  const query = useGetPrepSession(campaignId, characterId, sessionId, {
    query: {
      refetchInterval: (current) => {
        const data = current.state.data;
        if (data?.status === 200 && data.data.status === 'ANALYZING') return 1000;
        return false;
      },
    },
  });
  const session = query.data?.status === 200 ? query.data.data : undefined;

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

  const analyze = useAnalyzePrepSession({
    mutation: {
      onSuccess: (result) => {
        if (result.status !== 202) return;
        void query.refetch();
        invalidateLists();
      },
    },
  });

  const terminalKeyRef = useRef<string | null>(null);
  useEffect(() => {
    if (session && (session.status === 'COMPLETED' || session.status === 'FAILED')) {
      const key = `${session.id}:${session.status}`;
      if (terminalKeyRef.current !== key) {
        terminalKeyRef.current = key;
        invalidateLists();
      }
    }
  });

  if (query.isPending && !session) {
    return (
      <Card>
        <p role="status">Загружаем сцену…</p>
      </Card>
    );
  }

  if (query.isError && !session) {
    return (
      <Card role="alert" className="space-y-3">
        <p>Не удалось загрузить результаты сцены.</p>
        <Button variant="secondary" onClick={() => query.refetch()}>
          Повторить
        </Button>
      </Card>
    );
  }

  if (!session) {
    return null;
  }

  if (session.status === 'ANALYZING') {
    return (
      <Card className="space-y-3">
        <h2 className="text-lg font-semibold">Разбор сцены</h2>
        <p role="status">Идёт разбор транскрипта…</p>
      </Card>
    );
  }

  if (session.status === 'FAILED') {
    return (
      <Card className="space-y-4">
        <h2 className="text-lg font-semibold">Разбор сцены</h2>
        <p role="alert" className="text-sm text-[var(--danger)]">
          Не удалось разобрать сцену. Попробуйте ещё раз.
        </p>
        {analyze.error && (
          <p role="alert" className="text-sm text-[var(--danger)]">
            {aiErrorMessage(analyze.error, 'Не удалось запустить разбор. Попробуйте ещё раз.')}
          </p>
        )}
        <div className="flex flex-wrap gap-2">
          <Button
            onClick={() => analyze.mutate({ campaignId, characterId, sessionId })}
            disabled={analyze.isPending}
          >
            {analyze.isPending ? 'Запускаем разбор…' : 'Повторить разбор'}
          </Button>
          <Button variant="secondary" onClick={onNewScene}>
            Начать новую сцену
          </Button>
        </div>
      </Card>
    );
  }

  if (session.status === 'COMPLETED') {
    return (
      <Card className="space-y-5">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <h2 className="text-lg font-semibold">Разбор сцены</h2>
          <Button variant="secondary" onClick={onNewScene}>
            Начать новую сцену
          </Button>
        </div>
        {session.coachFeedback ? (
          <FeedbackView feedback={session.coachFeedback} />
        ) : (
          <p className="text-sm text-[var(--ink-muted)]">Разбор завершён.</p>
        )}
      </Card>
    );
  }

  return (
    <Card className="space-y-4">
      <h2 className="text-lg font-semibold">Сцена завершена</h2>
      <p>{EMPTY_TRANSCRIPT_MESSAGE}</p>
      <Button onClick={onNewScene}>Начать новую сцену</Button>
    </Card>
  );
}
