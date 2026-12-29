import { useQueryClient } from '@tanstack/react-query';
import { Link, useNavigate } from '@tanstack/react-router';
import { Plus, UserRound } from 'lucide-react';
import { useState } from 'react';
import {
  getGetCharacterQueryKey,
  getListCharactersQueryKey,
  useCreateCharacter,
  useListCharacters,
} from '@/api/generated/endpoints';
import { ApiError } from '@/api/http-client';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { formatCharacterDate, newCharacterDraft } from './character-utils';

const linkButtonClass =
  'inline-flex min-h-12 items-center justify-center rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-4 py-2.5 text-sm font-semibold text-[var(--ink-primary)] hover:opacity-90';

export function CharactersSection({ campaignId }: { campaignId: string }) {
  const client = useQueryClient();
  const navigate = useNavigate();
  const [page, setPage] = useState(0);
  const query = useListCharacters(campaignId, { page });
  const create = useCreateCharacter();
  const data = query.data?.status === 200 ? query.data.data : undefined;
  const missing = query.error instanceof ApiError && query.error.status === 404;

  async function createCharacter() {
    if (create.isPending) return;
    try {
      const response = await create.mutateAsync({
        campaignId,
        data: newCharacterDraft(),
      });
      if (response.status !== 201) return;
      client.setQueryData(getGetCharacterQueryKey(campaignId, response.data.id), {
        data: response.data,
        status: 200,
        headers: response.headers,
      });
      void client.invalidateQueries({ queryKey: getListCharactersQueryKey(campaignId) });
      await navigate({
        to: '/characters/$characterId',
        params: { characterId: response.data.id },
        search: { campaignId },
      });
    } catch {
      // The mutation error is rendered below the section heading.
    }
  }

  return (
    <section aria-labelledby="characters-heading" className="mt-8 space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 id="characters-heading" className="text-xl font-bold tracking-tight">
          Персонажи
        </h2>
        <Button disabled={create.isPending} onClick={createCharacter}>
          <Plus className="size-5" aria-hidden="true" />
          {create.isPending ? 'Создаём…' : 'Создать персонажа'}
        </Button>
      </div>

      {create.isError && (
        <p role="alert" className="text-sm text-[var(--danger)]">
          {create.error instanceof ApiError && create.error.status === 404
            ? 'Кампания не найдена.'
            : 'Не удалось создать персонажа. Попробуйте ещё раз.'}
        </p>
      )}

      <Card className="space-y-4">
        {query.isPending ? (
          <p role="status">Загружаем персонажей…</p>
        ) : query.isError || !data ? (
          <div role="alert" className="space-y-3">
            <p>{missing ? 'Кампания не найдена.' : 'Не удалось загрузить персонажей.'}</p>
            <Button variant="secondary" onClick={() => query.refetch()}>
              Повторить
            </Button>
          </div>
        ) : data.items.length === 0 ? (
          <div className="space-y-2 py-4 text-center">
            {page === 0 ? (
              <>
                <UserRound
                  className="mx-auto size-8 text-[var(--accent-brand)]"
                  aria-hidden="true"
                />
                <h3 className="font-semibold">Персонажей пока нет</h3>
                <p className="text-sm text-[var(--ink-muted)]">
                  Создайте персонажа, чтобы заполнить его характер, голос и состояние перед игрой.
                </p>
              </>
            ) : (
              <>
                <p>На этой странице нет персонажей.</p>
                <Button variant="secondary" onClick={() => setPage(0)}>
                  К первой странице
                </Button>
              </>
            )}
          </div>
        ) : (
          <>
            <ul className="space-y-3">
              {data.items.map((character) => (
                <li key={character.id}>
                  <article className="flex flex-wrap items-start justify-between gap-3 rounded-lg border border-[var(--border-subtle)] p-4">
                    <div className="min-w-0 space-y-1">
                      <h3 className="font-semibold wrap-anywhere">{character.name}</h3>
                      <p className="text-sm text-[var(--ink-muted)] wrap-anywhere">
                        {character.archetype || 'Архетип не указан'}
                      </p>
                      <p className="text-xs text-[var(--ink-muted)]">
                        Обновлён:{' '}
                        <time dateTime={character.updatedAt}>
                          {formatCharacterDate(character.updatedAt)}
                        </time>
                      </p>
                    </div>
                    <div className="flex flex-wrap gap-2">
                      <Link
                        to="/characters/$characterId"
                        params={{ characterId: character.id }}
                        search={{ campaignId }}
                        aria-label={`Редактировать персонажа «${character.name}»`}
                        className={linkButtonClass}
                      >
                        Редактировать
                      </Link>
                      <Link
                        to="/characters/$characterId/cheat-sheet"
                        params={{ characterId: character.id }}
                        search={{ campaignId }}
                        aria-label={`Шпаргалка персонажа «${character.name}»`}
                        className={linkButtonClass}
                      >
                        Шпаргалка
                      </Link>
                    </div>
                  </article>
                </li>
              ))}
            </ul>
            {data.total > data.size && (
              <nav
                aria-label="Страницы персонажей"
                className="flex items-center justify-center gap-3 text-sm"
              >
                <Button variant="secondary" disabled={page === 0} onClick={() => setPage(page - 1)}>
                  Назад
                </Button>
                <span>
                  {page + 1} из {Math.ceil(data.total / data.size)}
                </span>
                <Button
                  variant="secondary"
                  disabled={(page + 1) * data.size >= data.total}
                  onClick={() => setPage(page + 1)}
                >
                  Далее
                </Button>
              </nav>
            )}
          </>
        )}
      </Card>
    </section>
  );
}
