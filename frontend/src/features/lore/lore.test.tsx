import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryHistory, createRouter, RouterProvider } from '@tanstack/react-router';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getGetCurrentUserQueryKey } from '@/api/generated/endpoints';
import type { Campaign, LoreEntry, LoreSearchItem } from '@/api/generated/models';
import { router } from '@/router';

const campaignId = 'a7e7e0ca-6347-47cb-9e93-eab4fea56f35';
const entryId = '11111111-1111-4111-8111-111111111111';
const entry2Id = '22222222-2222-4222-8222-222222222222';
const createdId = '33333333-3333-4333-8333-333333333333';
const searchEntryId = '44444444-4444-4444-8444-444444444444';
const path = `/campaigns/${campaignId}`;
const notation = `/api/v1/campaigns/${campaignId}`;

const campaign: Campaign = {
  id: campaignId,
  title: 'Побережье',
  tone: 'Сказка',
  version: 1,
  worldLaws: { schemaVersion: 1, laws: [], taboos: [], atmosphere: '' },
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-02T00:00:00Z',
};

const entry: LoreEntry = {
  id: entryId,
  campaignId,
  entryType: 'NPC',
  title: 'Старый маяк',
  content: 'Смотритель знает о тумане больше всех.',
  tags: ['гавань'],
  pinned: true,
  version: 3,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-02T00:00:00Z',
};

const button = (name: string) => screen.getByRole('button', { name });
const request = vi.fn<typeof fetch>();

type Overrides = {
  loreList?: (url: URL) => Response;
  extra?: (url: URL, method: string, init?: RequestInit) => Response | undefined;
};

function openCampaignPage(overrides: Overrides = {}) {
  vi.stubGlobal('scrollTo', vi.fn());
  request.mockImplementation(async (input, init) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const url = new URL(raw, 'http://localhost');
    const method = (init?.method ?? 'GET').toUpperCase();
    const custom = overrides.extra?.(url, method, init);
    if (custom) return custom;
    if (method === 'GET' && url.pathname === notation) return Response.json(campaign);
    if (method === 'GET' && url.pathname === `${notation}/lore`) {
      return overrides.loreList?.(url) ?? Response.json({ items: [], page: 0, size: 20, total: 0 });
    }
    if (method === 'GET' && url.pathname === `${notation}/characters`) {
      return Response.json({ items: [], page: 0, size: 20, total: 0 });
    }
    throw new Error(`Unexpected request: ${method} ${url.pathname}${url.search}`);
  });
  vi.stubGlobal('fetch', request);
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  queryClient.setQueryData(getGetCurrentUserQueryKey(), { displayName: 'Игрок' });
  const testRouter = createRouter({
    routeTree: router.routeTree,
    history: createMemoryHistory({ initialEntries: [path] }),
    context: { queryClient },
  });
  render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={testRouter} />
    </QueryClientProvider>,
  );
  return userEvent.setup();
}

function loreRegion() {
  return screen.getByRole('region', { name: 'Лор кампании' });
}

function searchRegion() {
  return screen.getByRole('region', { name: 'Поиск по лору' });
}

afterEach(() => {
  request.mockReset();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('Lore', () => {
  it('validates a new lore entry, normalizes tag chips and sends the create payload', async () => {
    let created: LoreEntry | undefined;
    const user = openCampaignPage({
      loreList: () =>
        Response.json({
          items: created ? [created] : [],
          page: 0,
          size: 20,
          total: created ? 1 : 0,
        }),
      extra: (url, method, init) => {
        if (method === 'POST' && url.pathname === `${notation}/lore`) {
          const body = JSON.parse(String(init?.body)) as {
            entryType: LoreEntry['entryType'];
            title: string;
            content: string;
            tags: string[];
            pinned: boolean;
          };
          created = {
            id: createdId,
            campaignId,
            entryType: body.entryType,
            title: body.title,
            content: body.content,
            tags: body.tags,
            pinned: body.pinned,
            version: 1,
            createdAt: '2026-01-03T00:00:00Z',
            updatedAt: '2026-01-03T00:00:00Z',
          };
          return Response.json(created, { status: 201 });
        }
      },
    });

    await screen.findByText('Записей лора пока нет');
    await user.click(button('Добавить запись'));
    await user.click(button('Создать запись'));
    expect(await screen.findByText('Введите название записи.')).toBeVisible();
    expect(request.mock.calls.some(([, init]) => init?.method === 'POST')).toBe(false);

    await user.type(screen.getByLabelText(/Название записи/), '  Гавань  ');
    await user.selectOptions(screen.getByLabelText(/Тип записи/), 'LOCATION');
    await user.type(screen.getByLabelText('Содержание'), 'Туман скрывает огни.');

    const tagInput = screen.getByLabelText('Теги');
    await user.type(tagInput, '  Гавань  ');
    await user.click(button('Добавить тег'));
    expect(screen.getByText('гавань')).toBeVisible();

    await user.type(tagInput, '   ');
    await user.click(button('Добавить тег'));
    await user.type(tagInput, 'ГАВАНЬ');
    await user.click(button('Добавить тег'));
    expect(screen.getAllByRole('button', { name: /^Удалить тег / })).toHaveLength(1);

    await user.type(tagInput, 'Туман');
    await user.click(button('Добавить тег'));
    await user.click(button('Удалить тег туман'));
    expect(screen.queryByRole('button', { name: 'Удалить тег туман' })).not.toBeInTheDocument();
    await user.type(tagInput, 'Туман');
    await user.keyboard('{Enter}');
    expect(screen.getAllByRole('button', { name: /^Удалить тег / })).toHaveLength(2);

    await user.click(screen.getByRole('checkbox', { name: /Закрепить запись/ }));
    await user.click(button('Создать запись'));

    await screen.findByRole('heading', { name: 'Гавань' });
    const postCall = request.mock.calls.find(([, init]) => init?.method === 'POST');
    expect(postCall).toBeDefined();
    expect(String(postCall?.[0])).toBe(`${notation}/lore`);
    expect(JSON.parse(String(postCall?.[1]?.body))).toEqual({
      entryType: 'LOCATION',
      title: 'Гавань',
      content: 'Туман скрывает огни.',
      tags: ['гавань', 'туман'],
      pinned: true,
    });
  });

  it('maps 400 field errors from ProblemDetail.errors to lore form fields', async () => {
    const user = openCampaignPage({
      extra: (url, method) => {
        if (method === 'POST' && url.pathname === `${notation}/lore`) {
          return Response.json(
            {
              title: 'Validation failed',
              status: 400,
              errors: {
                title: 'Запись с таким названием уже есть',
                'tags[0]': 'Недопустимый тег',
                version: 'Общая ошибка',
              },
            },
            { status: 400 },
          );
        }
      },
    });

    await screen.findByText('Записей лора пока нет');
    await user.click(button('Добавить запись'));
    await user.type(screen.getByLabelText(/Название записи/), 'Гавань');
    await user.click(button('Создать запись'));

    expect(await screen.findByText('Запись с таким названием уже есть')).toBeVisible();
    expect(screen.getByLabelText(/Название записи/)).toHaveAccessibleDescription(
      'Запись с таким названием уже есть',
    );
    expect(screen.getByText('Недопустимый тег')).toBeVisible();
    expect(screen.getByText('Общая ошибка')).toBeVisible();
  });

  it('keeps the edited draft on 412 and resets the form after reloading the current version', async () => {
    const latest: LoreEntry = {
      ...entry,
      title: 'Маяк',
      content: 'Обновлённое описание.',
      tags: ['маяк'],
      pinned: false,
      version: 5,
    };
    let initialGetDone = false;
    let putCount = 0;
    const user = openCampaignPage({
      loreList: () => Response.json({ items: [entry], page: 0, size: 20, total: 1 }),
      extra: (url, method, init) => {
        if (url.pathname === `${notation}/lore/${entryId}` && method === 'GET') {
          if (!initialGetDone) {
            initialGetDone = true;
            return Response.json(entry);
          }
          return Response.json(latest);
        }
        if (url.pathname === `${notation}/lore/${entryId}` && method === 'PUT') {
          putCount += 1;
          if (putCount === 1) {
            return Response.json({ currentVersion: 4 }, { status: 412 });
          }
          const body = JSON.parse(String(init?.body)) as LoreEntry;
          const saved: LoreEntry = {
            ...latest,
            entryType: body.entryType,
            title: body.title,
            content: body.content,
            tags: body.tags,
            pinned: body.pinned,
            version: 6,
          };
          return Response.json(saved);
        }
      },
    });

    await screen.findByText('Старый маяк');
    await user.click(screen.getByRole('button', { name: 'Редактировать запись «Старый маяк»' }));
    const titleInput = await screen.findByLabelText(/Название записи/);
    expect(titleInput).toHaveValue(entry.title);
    await user.type(titleInput, '!');
    await user.click(button('Сохранить запись'));

    await screen.findByText('Запись изменена в другом окне');
    expect(button('Сохранить запись')).toBeDisabled();
    expect(titleInput).toHaveValue('Старый маяк!');
    const firstPut = request.mock.calls.find(([, init]) => init?.method === 'PUT');
    expect(JSON.parse(String(firstPut?.[1]?.body))).toMatchObject({
      title: 'Старый маяк!',
      version: 3,
    });

    await user.click(button('Загрузить актуальную версию'));
    await screen.findByDisplayValue('Маяк');
    expect(titleInput).toHaveValue('Маяк');
    expect(screen.getByLabelText('Содержание')).toHaveValue('Обновлённое описание.');
    expect(screen.getByText('маяк')).toBeVisible();
    expect(screen.queryByText('Запись изменена в другом окне')).not.toBeInTheDocument();
    expect(button('Сохранить запись')).toBeEnabled();

    await user.type(titleInput, '!');
    await user.click(button('Сохранить запись'));
    await screen.findByText('Изменения сохранены');
    const puts = request.mock.calls.filter(([, init]) => init?.method === 'PUT');
    expect(puts).toHaveLength(2);
    expect(JSON.parse(String(puts[1]?.[1]?.body))).toEqual({
      entryType: latest.entryType,
      title: 'Маяк!',
      content: latest.content,
      tags: latest.tags,
      pinned: latest.pinned,
      version: 5,
    });
  });

  it('paginates and filters lore entries by type, pinned state and normalized tag', async () => {
    const other: LoreEntry = {
      ...entry,
      id: entry2Id,
      title: 'Ночной порт',
      entryType: 'SECRET',
      tags: ['порт'],
      pinned: false,
    };
    const listCalls: URL[] = [];
    const user = openCampaignPage({
      loreList: (url) => {
        listCalls.push(url);
        if (
          url.searchParams.has('entryType') ||
          url.searchParams.has('pinned') ||
          url.searchParams.has('tag')
        ) {
          return Response.json({ items: [], page: 0, size: 1, total: 0 });
        }
        const page = Number(url.searchParams.get('page') ?? '0');
        return page === 0
          ? Response.json({ items: [entry], page: 0, size: 1, total: 2 })
          : Response.json({ items: [other], page: 1, size: 1, total: 2 });
      },
    });

    await screen.findByRole('heading', { name: 'Старый маяк' });
    const lore = loreRegion();
    expect(within(lore).getByText('Закреплено')).toBeVisible();
    expect(within(lore).getByText('#гавань')).toBeVisible();
    const nav = within(lore).getByRole('navigation', { name: 'Страницы лора' });
    expect(within(nav).getByText('1 из 2')).toBeVisible();
    await user.click(within(nav).getByRole('button', { name: 'Далее' }));
    await screen.findByRole('heading', { name: 'Ночной порт' });
    expect(listCalls.at(-1)?.searchParams.get('page')).toBe('1');
    expect(within(lore).getByText('#порт')).toBeVisible();

    await user.selectOptions(within(lore).getByLabelText('Тип'), 'SECRET');
    await within(lore).findByText('Ничего не найдено');
    let last = listCalls.at(-1);
    expect(last?.searchParams.get('entryType')).toBe('SECRET');
    expect(last?.searchParams.get('page')).toBe('0');

    await user.selectOptions(within(lore).getByLabelText('Закрепление'), 'true');
    await waitFor(() => expect(listCalls.at(-1)?.searchParams.get('pinned')).toBe('true'));
    last = listCalls.at(-1);
    expect(last?.searchParams.get('entryType')).toBe('SECRET');

    const tagFilter = within(lore).getByLabelText('Тег');
    await user.type(tagFilter, '  Гавань  ');
    await user.keyboard('{Enter}');
    await waitFor(() => expect(listCalls.at(-1)?.searchParams.get('tag')).toBe('гавань'));
    last = listCalls.at(-1);
    expect(last?.searchParams.get('entryType')).toBe('SECRET');
    expect(last?.searchParams.get('pinned')).toBe('true');

    await user.click(within(lore).getByRole('button', { name: 'Сбросить фильтры' }));
    await screen.findByRole('heading', { name: 'Старый маяк' });
    last = listCalls.at(-1);
    expect(last?.searchParams.has('entryType')).toBe(false);
    expect(last?.searchParams.has('pinned')).toBe(false);
    expect(last?.searchParams.has('tag')).toBe(false);
    expect(last?.searchParams.get('page')).toBe('0');
  });

  it('deletes a lore entry only after confirmation', async () => {
    const confirm = vi
      .spyOn(window, 'confirm')
      .mockReturnValueOnce(false)
      .mockReturnValueOnce(true);
    let entries = [entry];
    const user = openCampaignPage({
      loreList: () => Response.json({ items: entries, page: 0, size: 20, total: entries.length }),
      extra: (url, method) => {
        if (url.pathname === `${notation}/lore/${entryId}` && method === 'GET') {
          return Response.json(entry);
        }
        if (url.pathname === `${notation}/lore/${entryId}` && method === 'DELETE') {
          entries = [];
          return new Response(null, { status: 204 });
        }
      },
    });

    await screen.findByRole('heading', { name: 'Старый маяк' });
    await user.click(screen.getByRole('button', { name: 'Редактировать запись «Старый маяк»' }));
    await screen.findByLabelText(/Название записи/);
    await user.click(button('Удалить запись'));
    expect(confirm).toHaveBeenCalledTimes(1);
    expect(request.mock.calls.some(([, init]) => init?.method === 'DELETE')).toBe(false);

    await user.click(button('Удалить запись'));
    await screen.findByText('Записей лора пока нет');
    expect(confirm).toHaveBeenCalledTimes(2);
    const deleteCall = request.mock.calls.find(([, init]) => init?.method === 'DELETE');
    expect(String(deleteCall?.[0])).toBe(`${notation}/lore/${entryId}`);
    expect(screen.queryByText('Редактирование записи')).not.toBeInTheDocument();
  });
});

describe('Lore search', () => {
  it('does not send a blank query and shows a validation message', async () => {
    const searchCalls: URL[] = [];
    const user = openCampaignPage({
      extra: (url, method) => {
        if (method === 'GET' && url.pathname === `${notation}/lore/search`) {
          searchCalls.push(url);
          return Response.json({ items: [], page: 0, size: 20, total: 0 });
        }
      },
    });

    await screen.findByText('Записей лора пока нет');
    const search = searchRegion();
    await user.type(within(search).getByLabelText(/Поисковый запрос/), '   ');
    await user.click(within(search).getByRole('button', { name: 'Найти' }));

    expect(await within(search).findByText('Введите поисковый запрос.')).toBeVisible();
    expect(searchCalls).toHaveLength(0);
    expect(request.mock.calls.some(([input]) => String(input).includes('/lore/search'))).toBe(
      false,
    );
    expect(within(search).queryByText('Ничего не найдено')).not.toBeInTheDocument();
  });

  it('renders search results with snippet and matchedBy badges and paginates', async () => {
    const item: LoreSearchItem = {
      entryId: searchEntryId,
      title: 'Старый маяк',
      entryType: 'LOCATION',
      tags: ['гавань', 'огонь'],
      pinned: true,
      score: 0.0328,
      matchedBy: ['FTS', 'VECTOR'],
      snippet: 'Смотритель маяка видел туман...',
    };
    const second: LoreSearchItem = {
      ...item,
      entryId: entry2Id,
      title: 'Туманный берег',
      matchedBy: ['TRGM'],
      snippet: 'Второй результат.',
    };
    const searchCalls: URL[] = [];
    const user = openCampaignPage({
      extra: (url, method) => {
        if (method === 'GET' && url.pathname === `${notation}/lore/search`) {
          searchCalls.push(url);
          const page = url.searchParams.get('page') ?? '0';
          return page === '0'
            ? Response.json({ items: [item], page: 0, size: 1, total: 2 })
            : Response.json({ items: [second], page: 1, size: 1, total: 2 });
        }
      },
    });

    await screen.findByText('Записей лора пока нет');
    const search = searchRegion();
    await user.type(within(search).getByLabelText(/Поисковый запрос/), '  туман  ');
    await user.selectOptions(within(search).getByLabelText('Тип'), 'LOCATION');
    await user.type(within(search).getByLabelText('Тег'), '  Гавань  ');
    await user.click(within(search).getByRole('button', { name: 'Найти' }));

    await within(search).findByRole('heading', { name: 'Старый маяк' });
    expect(within(search).getByText('Смотритель маяка видел туман...')).toBeVisible();
    expect(within(search).getByText('FTS')).toBeVisible();
    expect(within(search).getByText('VECTOR')).toBeVisible();
    expect(within(search).getByText('Закреплено')).toBeVisible();
    expect(within(search).getByText('#гавань')).toBeVisible();
    expect(within(search).getByText('#огонь')).toBeVisible();
    expect(within(search).queryByText(/0\.0328/)).not.toBeInTheDocument();

    expect(searchCalls).toHaveLength(1);
    const first = searchCalls[0];
    expect(first?.searchParams.get('q')).toBe('туман');
    expect(first?.searchParams.get('entryType')).toBe('LOCATION');
    expect(first?.searchParams.get('tag')).toBe('гавань');
    expect(first?.searchParams.get('page')).toBe('0');

    const nav = within(search).getByRole('navigation', { name: 'Страницы результатов поиска' });
    expect(within(nav).getByText('1 из 2')).toBeVisible();
    await user.click(within(nav).getByRole('button', { name: 'Далее' }));
    await within(search).findByRole('heading', { name: 'Туманный берег' });
    expect(within(search).getByText('TRGM')).toBeVisible();
    expect(within(search).getByText('Второй результат.')).toBeVisible();
    expect(searchCalls).toHaveLength(2);
    expect(searchCalls[1]?.searchParams.get('page')).toBe('1');
    expect(searchCalls[1]?.searchParams.get('q')).toBe('туман');
  });

  it('shows empty and error states and retries a failed search', async () => {
    let calls = 0;
    const user = openCampaignPage({
      extra: (url, method) => {
        if (method === 'GET' && url.pathname === `${notation}/lore/search`) {
          calls += 1;
          if (calls === 1) {
            return Response.json({ items: [], page: 0, size: 20, total: 0 });
          }
          if (calls === 2) {
            return new Response(null, { status: 500 });
          }
          return Response.json({ items: [], page: 0, size: 20, total: 0 });
        }
      },
    });

    await screen.findByText('Записей лора пока нет');
    const search = searchRegion();
    const qInput = within(search).getByLabelText(/Поисковый запрос/);
    await user.type(qInput, 'дракон');
    await user.click(within(search).getByRole('button', { name: 'Найти' }));
    expect(await within(search).findByText('Ничего не найдено')).toBeVisible();

    await user.clear(qInput);
    await user.type(qInput, 'ошибка');
    await user.click(within(search).getByRole('button', { name: 'Найти' }));
    expect(
      await within(search).findByText('Не удалось выполнить поиск. Попробуйте ещё раз.'),
    ).toBeVisible();

    await user.click(within(search).getByRole('button', { name: 'Повторить' }));
    expect(await within(search).findByText('Ничего не найдено')).toBeVisible();
    expect(calls).toBe(3);
  });
});
