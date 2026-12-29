import { zodResolver } from '@hookform/resolvers/zod';
import { Search } from 'lucide-react';
import { useId, useState } from 'react';
import { useForm } from 'react-hook-form';
import { z } from 'zod';
import { useSearchLore } from '@/api/generated/endpoints';
import type { LoreEntryType, SearchLoreParams } from '@/api/generated/models';
import {
  SearchLoreQueryParams,
  searchLoreQueryQMax,
  searchLoreQueryQMin,
  searchLoreQueryTagMax,
} from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import {
  LORE_ENTRY_TYPE_LABELS,
  LORE_ENTRY_TYPES,
  MATCHED_BY_HINTS,
  normalizeTag,
} from './lore-utils';

const searchSchema = z.object({
  q: z
    .string()
    .trim()
    .min(searchLoreQueryQMin, 'Введите поисковый запрос.')
    .max(searchLoreQueryQMax, `Не более ${searchLoreQueryQMax} символов.`),
  entryType: z.preprocess(
    (value) => (value === '' ? undefined : value),
    SearchLoreQueryParams.shape.entryType,
  ),
  tag: z
    .string()
    .trim()
    .max(searchLoreQueryTagMax, `Не более ${searchLoreQueryTagMax} символов.`)
    .optional(),
});

type SearchValues = z.infer<typeof searchSchema>;

interface SubmittedSearch {
  q: string;
  entryType?: LoreEntryType;
  tag?: string;
}

export function LoreSearchSection({ campaignId }: { campaignId: string }) {
  const qId = useId();
  const typeId = useId();
  const tagId = useId();
  const qErrorId = `${qId}-error`;
  const [submitted, setSubmitted] = useState<SubmittedSearch | null>(null);
  const [page, setPage] = useState(0);
  const {
    register,
    handleSubmit,
    formState: { errors },
  } = useForm({
    defaultValues: { q: '', entryType: undefined, tag: '' },
    resolver: zodResolver(searchSchema),
    mode: 'onTouched',
  });

  function search(values: SearchValues) {
    const tag = normalizeTag(values.tag ?? '');
    setSubmitted({
      q: values.q,
      ...(values.entryType ? { entryType: values.entryType } : {}),
      ...(tag ? { tag } : {}),
    });
    setPage(0);
  }

  return (
    <section aria-labelledby="lore-search-heading" className="mt-8 space-y-4">
      <h2 id="lore-search-heading" className="text-xl font-bold tracking-tight">
        Поиск по лору
      </h2>
      <Card>
        <form noValidate onSubmit={handleSubmit(search)} className="space-y-4">
          <div className="grid gap-3 sm:grid-cols-[2fr_1fr_1fr]">
            <div className="space-y-1.5">
              <label htmlFor={qId} className="block text-sm font-medium">
                Поисковый запрос <span aria-hidden="true">*</span>
              </label>
              <input
                id={qId}
                type="search"
                maxLength={searchLoreQueryQMax}
                placeholder="Например, туман"
                className="form-control w-full rounded-lg px-3 py-2"
                aria-invalid={Boolean(errors.q)}
                aria-describedby={errors.q ? qErrorId : undefined}
                {...register('q')}
              />
              {errors.q && (
                <p id={qErrorId} role="alert" className="text-sm text-[var(--danger)]">
                  {errors.q.message}
                </p>
              )}
            </div>
            <div className="space-y-1.5">
              <label htmlFor={typeId} className="block text-sm font-medium">
                Тип
              </label>
              <select
                id={typeId}
                className="form-control w-full rounded-lg px-3 py-2"
                {...register('entryType')}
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
                maxLength={searchLoreQueryTagMax}
                placeholder="Необязательно"
                className="form-control w-full rounded-lg px-3 py-2"
                {...register('tag')}
              />
            </div>
          </div>
          <Button type="submit">
            <Search className="size-4" aria-hidden="true" />
            Найти
          </Button>
        </form>
      </Card>

      {submitted && (
        <LoreSearchResults
          campaignId={campaignId}
          search={submitted}
          page={page}
          onPageChange={setPage}
        />
      )}
    </section>
  );
}

function LoreSearchResults({
  campaignId,
  search,
  page,
  onPageChange,
}: {
  campaignId: string;
  search: SubmittedSearch;
  page: number;
  onPageChange: (page: number) => void;
}) {
  const params: SearchLoreParams = {
    q: search.q,
    ...(search.entryType ? { entryType: search.entryType } : {}),
    ...(search.tag ? { tag: search.tag } : {}),
    page,
  };
  const query = useSearchLore(campaignId, params);
  const data = query.data?.status === 200 ? query.data.data : undefined;

  if (query.isPending) {
    return (
      <Card>
        <p role="status">Ищем по лору…</p>
      </Card>
    );
  }

  if (query.isError || !data) {
    const missing = query.error instanceof ApiError && query.error.status === 404;
    return (
      <Card role="alert" className="space-y-3">
        <p>
          {missing ? 'Кампания не найдена.' : 'Не удалось выполнить поиск. Попробуйте ещё раз.'}
        </p>
        <Button variant="secondary" onClick={() => query.refetch()}>
          Повторить
        </Button>
      </Card>
    );
  }

  if (data.items.length === 0) {
    return (
      <Card className="space-y-2 py-6 text-center">
        {page === 0 ? (
          <>
            <h3 className="font-semibold">Ничего не найдено</h3>
            <p className="text-sm text-[var(--ink-muted)]">
              Попробуйте изменить запрос или убрать фильтры.
            </p>
          </>
        ) : (
          <>
            <p>На этой странице нет результатов.</p>
            <Button variant="secondary" onClick={() => onPageChange(0)}>
              К первой странице
            </Button>
          </>
        )}
      </Card>
    );
  }

  return (
    <Card className="space-y-4">
      <p role="status" className="text-sm text-[var(--ink-muted)]">
        Найдено записей: {data.total}
      </p>
      <ul className="space-y-3">
        {data.items.map((item) => (
          <li key={item.entryId}>
            <article
              className="space-y-2 rounded-lg border border-[var(--border-subtle)] p-4"
              title={`Релевантность: ${item.score.toFixed(4)}`}
            >
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div className="flex min-w-0 flex-wrap items-center gap-2">
                  <h3 className="font-semibold wrap-anywhere">{item.title}</h3>
                  <span className="rounded-md border border-[var(--border-subtle)] px-2 py-0.5 text-xs font-medium text-[var(--ink-muted)]">
                    {LORE_ENTRY_TYPE_LABELS[item.entryType]}
                  </span>
                  {item.pinned && (
                    <span className="rounded-full bg-[var(--accent-brand)] px-2 py-0.5 text-xs font-semibold text-[var(--accent-brand-ink)]">
                      Закреплено
                    </span>
                  )}
                </div>
                <ul aria-label="Совпадения" className="flex flex-wrap gap-1">
                  {item.matchedBy.map((badge) => (
                    <li
                      key={badge}
                      title={MATCHED_BY_HINTS[badge]}
                      className="rounded-full border border-[var(--accent-brand)] px-2 py-0.5 text-xs font-semibold text-[var(--accent-brand)]"
                    >
                      {badge}
                    </li>
                  ))}
                </ul>
              </div>
              {item.tags.length > 0 && (
                <ul aria-label="Теги" className="flex flex-wrap gap-2 text-xs">
                  {item.tags.map((tag) => (
                    <li
                      key={tag}
                      className="rounded-full bg-[var(--surface-muted)] px-2 py-0.5 text-[var(--ink-muted)]"
                    >
                      #{tag}
                    </li>
                  ))}
                </ul>
              )}
              <p className="text-sm text-[var(--ink-muted)] wrap-anywhere">{item.snippet}</p>
            </article>
          </li>
        ))}
      </ul>
      {data.total > data.size && (
        <nav
          aria-label="Страницы результатов поиска"
          className="flex items-center justify-center gap-3 text-sm"
        >
          <Button variant="secondary" disabled={page === 0} onClick={() => onPageChange(page - 1)}>
            Назад
          </Button>
          <span>
            {page + 1} из {Math.ceil(data.total / data.size)}
          </span>
          <Button
            variant="secondary"
            disabled={(page + 1) * data.size >= data.total}
            onClick={() => onPageChange(page + 1)}
          >
            Далее
          </Button>
        </nav>
      )}
    </Card>
  );
}
