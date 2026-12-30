import { getRouteApi, Link } from '@tanstack/react-router';
import { ArrowLeft, ClipboardList, Compass, MessageSquareText } from 'lucide-react';
import { useEffect } from 'react';
import { useGetCharacter } from '@/api/generated/endpoints';
import { GetCharacterParams } from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { AppShell } from '@/components/layout/AppShell';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { CharacterForm } from './CharacterForm';
import { rememberLastCharacter } from './character-utils';

const route = getRouteApi('/characters/$characterId');

const linkButtonClass =
  'inline-flex min-h-12 items-center justify-center gap-2 rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-4 py-2.5 text-sm font-semibold text-[var(--ink-primary)] hover:opacity-90';

export function CharacterPage() {
  const { user } = route.useRouteContext();
  const { characterId } = route.useParams();
  const { campaignId } = route.useSearch();
  const valid = GetCharacterParams.safeParse({ campaignId, characterId }).success;
  // Start a new draft from a fresh read when returning to the editor.
  const query = useGetCharacter(campaignId ?? '', characterId, {
    query: { enabled: valid, gcTime: 0 },
  });
  const character = query.data?.status === 200 ? query.data.data : undefined;
  const missing = !valid || (query.error instanceof ApiError && query.error.status === 404);

  useEffect(() => {
    // Only remember a character after it actually loaded, so a broken link cannot overwrite the home shortcut.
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
          {missing ? 'Персонаж не найден' : (character?.name ?? 'Персонаж')}
        </h1>
        {!missing && campaignId && (
          <div className="flex flex-wrap gap-2">
            <Link
              to="/characters/$characterId/prep"
              params={{ characterId }}
              search={{ campaignId }}
              className={linkButtonClass}
            >
              <MessageSquareText className="size-5" aria-hidden="true" />
              Подготовка к игре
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
      {!missing && (
        <Card>
          {character ? (
            <CharacterForm
              key={characterId}
              character={character}
              reload={async () => {
                const result = await query.refetch();
                if (result.isSuccess && result.data.status === 200) return result.data.data;
              }}
            />
          ) : query.isPending ? (
            <p role="status">Загружаем персонажа…</p>
          ) : (
            <div role="alert" className="space-y-3">
              <p>Не удалось загрузить персонажа.</p>
              <Button variant="secondary" onClick={() => query.refetch()}>
                Повторить
              </Button>
            </div>
          )}
        </Card>
      )}
    </AppShell>
  );
}
