import { getRouteApi, Link } from '@tanstack/react-router';
import { ArrowLeft, ClipboardList, Compass } from 'lucide-react';
import { useEffect } from 'react';
import { useGetCharacter } from '@/api/generated/endpoints';
import { GetCharacterParams } from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { AppShell } from '@/components/layout/AppShell';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { rememberLastCharacter } from '@/features/characters/character-utils';
import { BlitzSection } from './BlitzSection';
import { ChallengesSection } from './ChallengesSection';
import { TranscriptAnalysisSection } from './TranscriptAnalysisSection';

const route = getRouteApi('/characters/$characterId/prep');

const linkButtonClass =
  'inline-flex min-h-12 items-center justify-center gap-2 rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-4 py-2.5 text-sm font-semibold text-[var(--ink-primary)] hover:opacity-90';

export function PrepPage() {
  const { user } = route.useRouteContext();
  const { characterId } = route.useParams();
  const { campaignId } = route.useSearch();
  const valid = GetCharacterParams.safeParse({ campaignId, characterId }).success;
  const query = useGetCharacter(campaignId ?? '', characterId, {
    query: { enabled: valid, gcTime: 0 },
  });
  const character = query.data?.status === 200 ? query.data.data : undefined;
  const missing = !valid || (query.error instanceof ApiError && query.error.status === 404);

  useEffect(() => {
    if (character && campaignId) rememberLastCharacter(campaignId, characterId);
  }, [character, campaignId, characterId]);

  return (
    <AppShell userDisplayName={user.displayName}>
      {campaignId ? (
        <Link
          to="/campaigns/$campaignId"
          params={{ campaignId }}
          className="inline-flex items-center gap-2 text-sm hover:underline"
        >
          <ArrowLeft className="size-4" aria-hidden="true" />К кампании
        </Link>
      ) : (
        <Link to="/campaigns" className="inline-flex items-center gap-2 text-sm hover:underline">
          <ArrowLeft className="size-4" aria-hidden="true" />
          Все кампании
        </Link>
      )}

      <div className="my-6 flex flex-wrap items-center justify-between gap-3">
        <h1
          id="main-content"
          tabIndex={-1}
          className="wrap-anywhere text-2xl font-bold tracking-tight"
        >
          {missing
            ? 'Персонаж не найден'
            : character
              ? `Подготовка: ${character.name}`
              : 'Подготовка персонажа'}
        </h1>
        {!missing && character && campaignId && (
          <div className="flex flex-wrap gap-2">
            <Link
              to="/characters/$characterId"
              params={{ characterId }}
              search={{ campaignId }}
              className={linkButtonClass}
            >
              <ArrowLeft className="size-4" aria-hidden="true" />К персонажу
            </Link>
            <Link
              to="/characters/$characterId/voice"
              params={{ characterId }}
              search={{ campaignId }}
              className={linkButtonClass}
            >
              <Compass className="size-5" aria-hidden="true" />
              Этюд / Дилемма
            </Link>
            <Link
              to="/characters/$characterId/cheat-sheet"
              params={{ characterId }}
              search={{ campaignId }}
              className={linkButtonClass}
            >
              <ClipboardList className="size-5" aria-hidden="true" />
              Шпаргалка
            </Link>
          </div>
        )}
      </div>

      {missing ? (
        <Card className="space-y-3">
          <p>Персонаж или кампания не найдены. Возможно, ссылка устарела.</p>
          <Link to="/campaigns" className={linkButtonClass}>
            Все кампании
          </Link>
        </Card>
      ) : query.isPending ? (
        <Card>
          <p role="status">Загружаем персонажа…</p>
        </Card>
      ) : query.isError || !character ? (
        <Card role="alert" className="space-y-3">
          <p>Не удалось загрузить персонажа.</p>
          <Button variant="secondary" onClick={() => query.refetch()}>
            Повторить
          </Button>
        </Card>
      ) : (
        campaignId && (
          <div className="space-y-6">
            <PrepSections campaignId={campaignId} characterId={characterId} />
          </div>
        )
      )}
    </AppShell>
  );
}

function PrepSections({ campaignId, characterId }: { campaignId: string; characterId: string }) {
  return (
    <>
      <section aria-labelledby="prep-blitz-heading">
        <BlitzSection campaignId={campaignId} characterId={characterId} />
      </section>
      <section aria-labelledby="prep-challenges-heading">
        <ChallengesSection campaignId={campaignId} characterId={characterId} />
      </section>
      <section aria-labelledby="prep-transcript-heading">
        <TranscriptAnalysisSection campaignId={campaignId} characterId={characterId} />
      </section>
    </>
  );
}
