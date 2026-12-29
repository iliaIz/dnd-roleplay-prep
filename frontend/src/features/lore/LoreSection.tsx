import { Pin, Plus, RotateCcw } from 'lucide-react';
import { useId, useState } from 'react';
import { useGetLoreEntry, useListLoreEntries } from '@/api/generated/endpoints';
import type { ListLoreEntriesParams, LoreEntryType } from '@/api/generated/models';
import { listLoreEntriesQueryTagMax } from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { LoreEntryForm } from './LoreEntryForm';
import { LORE_ENTRY_TYPE_LABELS, LORE_ENTRY_TYPES, normalizeTag } from './lore-utils';

type PinnedFilter = '' | 'true' | 'false';

export function LoreSection({ campaignId }: { campaignId: string }) {
  const typeId = useId();
  const tagId = useId();
  const pinnedId = useId();
  const [page, setPage] = useState(0);
  const [entryType, setEntryType] = useState<LoreEntryType | ''>('');
  const [pinned, setPinned] = useState<PinnedFilter>('');
  const [tagDraft, setTagDraft] = useState('');
  const [tag, setTag] = useState('');
  const [creating, setCreating] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);

  const params: ListLoreEntriesParams = {
    page,
    ...(entryType ? { entryType } : {}),
    ...(tag ? { tag } : {}),
    ...(pinned ? { pinned: pinned === 'true' } : {}),
  };
  const query = useListLoreEntries(campaignId, params);
  const data = query.data?.status === 200 ? query.data.data : undefined;
  const hasFilters = Boolean(entryType || tag || pinned);

  function applyTag() {
    setTag(normalizeTag(tagDraft));
    setPage(0);
  }

  function resetFilters() {
    setEntryType('');
    setPinned('');
    setTagDraft('');
    setTag('');
    setPage(0);
  }

  const missing = query.error instanceof ApiError && query.error.status === 404;

  return (
    <section aria-labelledby="lore-heading" className="mt-8 space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 id="lore-heading" className="text-xl font-bold tracking-tight">
          Лор кампании
        </h2>
        {!creating && !editingId && (
          <Button onClick={() => setCreating(true)}>
            <Plus className="size-5" aria-hidden="true" />
            Добавить запись
          </Button>
        )}
      </div>

      {creating && (
        <Card className="space-y-5">
          <h3 className="text-lg font-semibold">Новая запись лора</h3>
          <LoreEntryForm campaignId={campaignId} onClose={() => setCreating(false)} />
        </Card>
      )}

      {editingId && (
        <LoreEditPanel
          key={editingId}
          campaignId={campaignId}
          entryId={editingId}
          onClose={() => setEditingId(null)}
        />
      )}

      <Card className="space-y-4">
        <div className="grid gap-3 sm:grid-cols-3">
          <div className="space-y-1.5">
            <label htmlFor={typeId} className="block text-sm font-medium">
              Тип
            </label>
            <select
              id={typeId}
              value={entryType}
              onChange={(event) => {
                setEntryType(event.target.value as LoreEntryType | '');
                setPage(0);
              }}
              className="form-control w-full rounded-lg px-3 py-2"
            >
              <option value="">Все типы</option>
              {LORE_ENTRY_TYPES.map((type) => (
                <option key={type} value={type}>
                  {LORE_ENTRY_TYPE_LABELS[type]}
                </option>
              ))}
            </select>
          </div>
          <div className="space-y-1.5">
            <label htmlFor={tagId} className="block text-sm font-medium">
              Тег
            </label>
            <input
              id={tagId}
              value={tagDraft}
              maxLength={listLoreEntriesQueryTagMax}
              placeholder="Например, гавань"
              className="form-control w-full rounded-lg px-3 py-2"
              onChange={(event) => setTagDraft(event.target.value)}
              onBlur={applyTag}
              onKeyDown={(event) => {
                if (event.key === 'Enter') {
                  event.preventDefault();
                  applyTag();
                }
              }}
            />
          </div>
          <div className="space-y-1.5">
            <label htmlFor={pinnedId} className="block text-sm font-medium">
              Закрепление
            </label>
            <select
              id={pinnedId}
              value={pinned}
              onChange={(event) => {
                setPinned(event.target.value as PinnedFilter);
                setPage(0);
              }}
              className="form-control w-full rounded-lg px-3 py-2"
            >
              <option value="">Все записи</option>
              <option value="true">Только закреплённые</option>
              <option value="false">Без закрепления</option>
            </select>
          </div>
        </div>
        {hasFilters && (
          <Button variant="ghost" onClick={resetFilters}>
            <RotateCcw className="size-4" aria-hidden="true" />
            Сбросить фильтры
          </Button>
        )}

        {query.isPending ? (
          <p role="status">Загружаем лор…</p>
        ) : query.isError || !data ? (
          <div role="alert" className="space-y-3">
            <p>{missing ? 'Кампания не найдена.' : 'Не удалось загрузить лор.'}</p>
            <Button variant="secondary" onClick={() => query.refetch()}>
              Повторить
            </Button>
          </div>
        ) : data.items.length === 0 ? (
          <div className="space-y-2 py-4 text-center">
            {page === 0 ? (
              hasFilters ? (
                <>
                  <h3 className="font-semibold">Ничего не найдено</h3>
                  <p className="text-sm text-[var(--ink-muted)]">
                    Попробуйте изменить фильтры или сбросить их.
                  </p>
                </>
              ) : (
                <>
                  <h3 className="font-semibold">Записей лора пока нет</h3>
                  <p className="text-sm text-[var(--ink-muted)]">
                    Добавьте NPC, локации, фракции, события и секреты, чтобы держать мир под рукой.
                  </p>
                </>
              )
            ) : (
              <>
                <p>На этой странице нет записей.</p>
                <Button variant="secondary" onClick={() => setPage(0)}>
                  К первой странице
                </Button>
              </>
            )}
          </div>
        ) : (
          <>
            <ul className="space-y-3">
              {data.items.map((entry) => (
                <li key={entry.id}>
                  <article className="space-y-2 rounded-lg border border-[var(--border-subtle)] p-4">
                    <div className="flex flex-wrap items-start justify-between gap-3">
                      <div className="min-w-0 space-y-1.5">
                        <div className="flex flex-wrap items-center gap-2">
                          <h3 className="font-semibold wrap-anywhere">{entry.title}</h3>
                          {entry.pinned && (
                            <span className="inline-flex items-center gap-1 rounded-full bg-[var(--accent-brand)] px-2 py-0.5 text-xs font-semibold text-[var(--accent-brand-ink)]">
                              <Pin className="size-3" aria-hidden="true" />
                              Закреплено
                            </span>
                          )}
                        </div>
                        <div className="flex flex-wrap items-center gap-2 text-xs text-[var(--ink-muted)]">
                          <span className="rounded-md border border-[var(--border-subtle)] px-2 py-0.5 font-medium">
                            {LORE_ENTRY_TYPE_LABELS[entry.entryType]}
                          </span>
                          {entry.tags.map((entryTag) => (
                            <span
                              key={entryTag}
                              className="rounded-full bg-[var(--surface-muted)] px-2 py-0.5"
                            >
                              #{entryTag}
                            </span>
                          ))}
                        </div>
                      </div>
                      <Button
                        variant="secondary"
                        aria-label={`Редактировать запись «${entry.title}»`}
                        onClick={() => {
                          setCreating(false);
                          setEditingId(entry.id);
                        }}
                      >
                        Редактировать
                      </Button>
                    </div>
                    {entry.content && (
                      <p className="line-clamp-2 text-sm whitespace-pre-line text-[var(--ink-muted)] wrap-anywhere">
                        {entry.content}
                      </p>
                    )}
                  </article>
                </li>
              ))}
            </ul>
            {data.total > data.size && (
              <nav
                aria-label="Страницы лора"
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

function LoreEditPanel({
  campaignId,
  entryId,
  onClose,
}: {
  campaignId: string;
  entryId: string;
  onClose: () => void;
}) {
  const query = useGetLoreEntry(campaignId, entryId, { query: { gcTime: 0 } });
  const entry = query.data?.status === 200 ? query.data.data : undefined;

  return (
    <Card className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h3 className="text-lg font-semibold">Редактирование записи</h3>
        <Button variant="ghost" onClick={onClose}>
          Закрыть
        </Button>
      </div>
      {entry ? (
        <LoreEntryForm
          campaignId={campaignId}
          entry={entry}
          onClose={onClose}
          reload={async () => {
            const result = await query.refetch();
            if (result.isSuccess && result.data.status === 200) return result.data.data;
          }}
        />
      ) : query.isPending ? (
        <p role="status">Загружаем запись…</p>
      ) : (
        <div role="alert" className="space-y-3">
          <p>
            {query.error instanceof ApiError && query.error.status === 404
              ? 'Запись не найдена.'
              : 'Не удалось загрузить запись.'}
          </p>
          <Button variant="secondary" onClick={() => query.refetch()}>
            Повторить
          </Button>
        </div>
      )}
    </Card>
  );
}
