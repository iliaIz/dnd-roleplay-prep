import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryHistory, createRouter, RouterProvider } from '@tanstack/react-router';
import { fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getGetCurrentUserQueryKey } from '@/api/generated/endpoints';
import type {
  Campaign,
  Character,
  CharacterCreateRequest,
  CharacterUpdateRequest,
} from '@/api/generated/models';
import { router } from '@/router';
import { LAST_CHARACTER_STORAGE_KEY, toUpdateCharacterPayload } from './character-utils';

const campaignId = 'a7e7e0ca-6347-47cb-9e93-eab4fea56f35';
const characterId = '55555555-5555-4555-8555-555555555555';
const createdId = '66666666-6666-4666-8666-666666666666';
const campaignPath = `/campaigns/${campaignId}`;
const notation = `/api/v1/campaigns/${campaignId}`;
const editorPath = `/characters/${characterId}?campaignId=${campaignId}`;

const campaign: Campaign = {
  id: campaignId,
  title: 'Побережье',
  tone: 'Сказка',
  version: 1,
  worldLaws: { schemaVersion: 1, laws: [], taboos: [], atmosphere: '' },
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-02T00:00:00Z',
};

const character: Character = {
  id: characterId,
  campaignId,
  name: 'Мара',
  archetype: 'Наёмница',
  coreIdentity: {
    schemaVersion: 1,
    goal: 'Найти брата',
    wound: 'Предательство',
    principles: ['Не бросаю своих'],
    fears: ['Одиночество'],
    antiPatterns: ['Контроль'],
  },
  voiceProfile: {
    schemaVersion: 1,
    pace: 'Неспешно',
    favoritePhrases: ['Спокойно'],
    verbalTics: ['Хм'],
    physicalHabits: ['Потирает подбородок'],
  },
  sessionState: { schemaVersion: 1, emotionalTone: 'Настороженно', activeHooks: ['Долг гильдии'] },
  version: 3,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-02T00:00:00Z',
};

const request = vi.fn<typeof fetch>();
const button = (name: string) => screen.getByRole('button', { name });
const textbox = (name: string | RegExp) => screen.getByRole('textbox', { name });
const emptyPage = () => Response.json({ items: [], page: 0, size: 20, total: 0 });

type Handler = (url: URL, method: string, init?: RequestInit) => Response | undefined;

function openPage(url: string, handler: Handler) {
  vi.stubGlobal('scrollTo', vi.fn());
  request.mockImplementation(async (input, init) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const parsed = new URL(raw, 'http://localhost');
    const method = (init?.method ?? 'GET').toUpperCase();
    const custom = handler(parsed, method, init);
    if (custom) return custom;
    throw new Error(`Unexpected request: ${method} ${parsed.pathname}${parsed.search}`);
  });
  vi.stubGlobal('fetch', request);
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  queryClient.setQueryData(getGetCurrentUserQueryKey(), { displayName: 'Игрок' });
  const testRouter = createRouter({
    routeTree: router.routeTree,
    history: createMemoryHistory({ initialEntries: [url] }),
    context: { queryClient },
  });
  render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={testRouter} />
    </QueryClientProvider>,
  );
  return userEvent.setup();
}

function campaignHandler(extra?: Handler, characterItems: Character[] = []): Handler {
  return (url, method, init) => {
    const custom = extra?.(url, method, init);
    if (custom) return custom;
    if (method === 'GET' && url.pathname === notation) return Response.json(campaign);
    if (method === 'GET' && url.pathname === `${notation}/lore`) return emptyPage();
    if (method === 'GET' && url.pathname === `${notation}/characters`) {
      return Response.json({
        items: characterItems,
        page: 0,
        size: 20,
        total: characterItems.length,
      });
    }
    return undefined;
  };
}

function editorHandler(extra?: Handler): Handler {
  return (url, method, init) => {
    const custom = extra?.(url, method, init);
    if (custom) return custom;
    if (method === 'GET' && url.pathname === `${notation}/characters/${characterId}`) {
      return Response.json(character);
    }
    return undefined;
  };
}

function putCalls() {
  return request.mock.calls.filter(([, init]) => init?.method === 'PUT');
}

function putBody(callIndex = 0) {
  const call = putCalls()[callIndex];
  return JSON.parse(String(call?.[1]?.body)) as CharacterUpdateRequest;
}

afterEach(() => {
  request.mockReset();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

describe('Characters', () => {
  it('lists characters on the campaign page and creates one with default blocks before opening the editor', async () => {
    let created: Character | undefined;
    const user = openPage(
      campaignPath,
      campaignHandler(
        (url, method, init) => {
          if (method === 'POST' && url.pathname === `${notation}/characters`) {
            const body = JSON.parse(String(init?.body)) as CharacterCreateRequest;
            created = {
              ...character,
              ...body,
              archetype: body.archetype ?? '',
              id: createdId,
              name: body.name,
              version: 1,
            };
            return Response.json(created, { status: 201 });
          }
          if (
            method === 'GET' &&
            created &&
            url.pathname === `${notation}/characters/${createdId}`
          ) {
            return Response.json(created);
          }
          return undefined;
        },
        [character],
      ),
    );

    await screen.findByRole('heading', { name: 'Мара' });
    const region = screen.getByRole('region', { name: 'Персонажи' });
    expect(within(region).getByText('Наёмница')).toBeVisible();
    expect(
      within(region).getByRole('link', { name: 'Редактировать персонажа «Мара»' }),
    ).toHaveAttribute('href', `/characters/${characterId}?campaignId=${campaignId}`);
    expect(
      within(region).getByRole('link', { name: 'Шпаргалка персонажа «Мара»' }),
    ).toHaveAttribute('href', `/characters/${characterId}/cheat-sheet?campaignId=${campaignId}`);

    await user.click(button('Создать персонажа'));
    await screen.findByRole('heading', { name: 'Новый персонаж' });
    const postCall = request.mock.calls.find(([, init]) => init?.method === 'POST');
    expect(String(postCall?.[0])).toBe(`${notation}/characters`);
    expect(JSON.parse(String(postCall?.[1]?.body))).toEqual({
      name: 'Новый персонаж',
      archetype: '',
      coreIdentity: {
        schemaVersion: 1,
        goal: '',
        wound: '',
        principles: [],
        fears: [],
        antiPatterns: [],
      },
      voiceProfile: {
        schemaVersion: 1,
        pace: '',
        favoritePhrases: [],
        verbalTics: [],
        physicalHabits: [],
      },
      sessionState: { schemaVersion: 1, emotionalTone: '', activeHooks: [] },
    });
    expect(textbox(/Имя персонажа/)).toHaveValue('Новый персонаж');
    expect(screen.getByRole('link', { name: 'Шпаргалка' })).toHaveAttribute(
      'href',
      `/characters/${createdId}/cheat-sheet?campaignId=${campaignId}`,
    );
    expect(screen.getByRole('link', { name: 'Подготовка к игре' })).toHaveAttribute(
      'href',
      `/characters/${createdId}/prep?campaignId=${campaignId}`,
    );
    expect(screen.getByRole('link', { name: 'Этюд / Дилемма' })).toHaveAttribute(
      'href',
      `/characters/${createdId}/voice?campaignId=${campaignId}`,
    );
    expect(screen.getByRole('link', { name: 'К кампании' })).toHaveAttribute('href', campaignPath);
  });

  it('reports a failed character creation on the campaign page', async () => {
    const user = openPage(
      campaignPath,
      campaignHandler((url, method) => {
        if (method === 'POST' && url.pathname === `${notation}/characters`) {
          return new Response(null, { status: 500 });
        }
        return undefined;
      }),
    );

    await screen.findByText('Персонажей пока нет');
    await user.click(button('Создать персонажа'));
    expect(
      await screen.findByText('Не удалось создать персонажа. Попробуйте ещё раз.'),
    ).toBeVisible();
    expect(screen.getByRole('heading', { name: campaign.title })).toBeVisible();
  });

  it('adds and removes list rows without losing other fields', async () => {
    const user = openPage(editorPath, editorHandler());

    expect(await screen.findByDisplayValue('Мара')).toBeVisible();
    expect(textbox('Принцип 1')).toHaveValue('Не бросаю своих');

    await user.click(button('Добавить принцип'));
    expect(textbox('Принцип 2')).toHaveValue('');
    await user.type(textbox('Принцип 2'), 'Держу слово');
    await user.click(button('Удалить принцип 1'));
    expect(screen.queryByRole('textbox', { name: 'Принцип 2' })).not.toBeInTheDocument();
    expect(textbox('Принцип 1')).toHaveValue('Держу слово');

    await user.click(button('Добавить страх'));
    await user.type(textbox('Страх 2'), 'Тьма');
    await user.click(button('Удалить страх 2'));
    expect(screen.queryByRole('textbox', { name: 'Страх 2' })).not.toBeInTheDocument();
    expect(textbox('Страх 1')).toHaveValue('Одиночество');

    await user.click(button('Добавить фразу'));
    await user.type(textbox('Фраза 2'), 'Спокойно, только спокойно');
    await user.click(button('Добавить крючок'));
    await user.type(textbox('Крючок 2'), 'Тайна гавани');
    await user.click(button('Удалить крючок 1'));
    expect(textbox('Крючок 1')).toHaveValue('Тайна гавани');
    expect(screen.queryByRole('textbox', { name: 'Крючок 2' })).not.toBeInTheDocument();
  });

  it('serializes the edited form to a camelCase wire payload and increments the version after saving', async () => {
    const user = openPage(
      editorPath,
      editorHandler((_url, method, init) => {
        if (method === 'PUT') {
          const body = JSON.parse(String(init?.body)) as CharacterUpdateRequest;
          return Response.json({ ...character, ...body, version: body.version + 1 });
        }
        return undefined;
      }),
    );

    await screen.findByDisplayValue('Мара');
    const name = textbox(/Имя персонажа/);
    await user.clear(name);
    await user.type(name, '  Мара Ветрова  ');
    const archetype = textbox('Архетип');
    await user.clear(archetype);
    await user.type(archetype, 'Наёмница с принципами');
    const goal = textbox('Цель');
    await user.clear(goal);
    await user.type(goal, 'Защитить гавань');

    await user.click(button('Добавить принцип'));
    await user.click(button('Добавить принцип'));
    await user.type(textbox('Принцип 3'), '  Держу слово  ');
    await user.click(button('Добавить фразу'));
    fireEvent.change(textbox('Фраза 2'), { target: { value: '   ' } });
    await user.click(button('Добавить крючок'));
    await user.type(textbox('Крючок 2'), 'Долг гавани');

    await user.click(button('Сохранить персонажа'));
    await screen.findByText('Изменения сохранены');
    expect(putCalls()).toHaveLength(1);
    expect(String(putCalls()[0]?.[0])).toBe(`${notation}/characters/${characterId}`);
    expect(putBody()).toEqual({
      name: 'Мара Ветрова',
      archetype: 'Наёмница с принципами',
      coreIdentity: {
        schemaVersion: 1,
        goal: 'Защитить гавань',
        wound: 'Предательство',
        principles: ['Не бросаю своих', 'Держу слово'],
        fears: ['Одиночество'],
        antiPatterns: ['Контроль'],
      },
      voiceProfile: {
        schemaVersion: 1,
        pace: 'Неспешно',
        favoritePhrases: ['Спокойно'],
        verbalTics: ['Хм'],
        physicalHabits: ['Потирает подбородок'],
      },
      sessionState: {
        schemaVersion: 1,
        emotionalTone: 'Настороженно',
        activeHooks: ['Долг гильдии', 'Долг гавани'],
      },
      version: 3,
    });

    await user.type(name, '!');
    await user.click(button('Сохранить персонажа'));
    await screen.findByText('Изменения сохранены');
    expect(putCalls()).toHaveLength(2);
    expect(putBody(1).version).toBe(4);
    expect(putBody(1).name).toBe('Мара Ветрова!');
  });

  it('serializes all nine string lists for the JSONB wire format and drops blank rows', () => {
    const payload = toUpdateCharacterPayload({
      name: '  Мара  ',
      archetype: 'Наёмница',
      coreIdentity: {
        schemaVersion: 1,
        goal: 'Цель',
        wound: '',
        principles: [' Не бросаю своих ', '', '   ', 'Держу слово'],
        fears: ['Одиночество', ''],
        antiPatterns: ['  Контроль  '],
      },
      voiceProfile: {
        schemaVersion: 1,
        pace: 'Неспешно',
        favoritePhrases: ['Спокойно', '  '],
        verbalTics: ['Хм', ''],
        physicalHabits: ['Потирает подбородок'],
      },
      sessionState: { schemaVersion: 1, emotionalTone: '', activeHooks: ['', 'Долг гильдии'] },
      version: 7,
    });

    expect(payload).toEqual({
      name: 'Мара',
      archetype: 'Наёмница',
      coreIdentity: {
        schemaVersion: 1,
        goal: 'Цель',
        wound: '',
        principles: ['Не бросаю своих', 'Держу слово'],
        fears: ['Одиночество'],
        antiPatterns: ['Контроль'],
      },
      voiceProfile: {
        schemaVersion: 1,
        pace: 'Неспешно',
        favoritePhrases: ['Спокойно'],
        verbalTics: ['Хм'],
        physicalHabits: ['Потирает подбородок'],
      },
      sessionState: { schemaVersion: 1, emotionalTone: '', activeHooks: ['Долг гильдии'] },
      version: 7,
    });
    expect(Object.keys(payload.coreIdentity)).toEqual([
      'schemaVersion',
      'goal',
      'wound',
      'principles',
      'fears',
      'antiPatterns',
    ]);
    expect(Object.keys(payload.voiceProfile)).toEqual([
      'schemaVersion',
      'pace',
      'favoritePhrases',
      'verbalTics',
      'physicalHabits',
    ]);
    expect(Object.keys(payload.sessionState)).toEqual([
      'schemaVersion',
      'emotionalTone',
      'activeHooks',
    ]);
  });

  it('keeps a conflicted draft until an explicit reload of the actual version, then saves that version', async () => {
    const latest: Character = {
      ...character,
      name: 'Маяк',
      version: 5,
      sessionState: {
        schemaVersion: 1,
        emotionalTone: 'Спокойно',
        activeHooks: ['Новый крючок'],
      },
    };
    let gets = 0;
    let puts = 0;
    const user = openPage(
      editorPath,
      editorHandler((url, method, init) => {
        if (method === 'PUT') {
          puts += 1;
          const body = JSON.parse(String(init?.body)) as CharacterUpdateRequest;
          if (puts === 1) {
            return Response.json({ status: 412, currentVersion: 4 }, { status: 412 });
          }
          return Response.json({ ...latest, ...body, version: body.version + 1 });
        }
        if (method === 'GET' && url.pathname === `${notation}/characters/${characterId}`) {
          gets += 1;
          if (gets === 1) return Response.json(character);
          if (gets === 2) return new Response(null, { status: 500 });
          return Response.json(latest);
        }
        return undefined;
      }),
    );

    await screen.findByDisplayValue('Мара');
    await user.type(textbox(/Имя персонажа/), '!');
    await user.click(button('Сохранить персонажа'));

    await screen.findByText('Запись изменена в другом окне');
    expect(screen.getByText(/версия 4/)).toBeVisible();
    expect(button('Сохранить персонажа')).toBeDisabled();
    expect(textbox(/Имя персонажа/)).toHaveValue('Мара!');
    expect(putBody()).toMatchObject({ name: 'Мара!', version: 3 });

    await user.click(button('Загрузить актуальную версию'));
    await screen.findByText('Не удалось загрузить персонажа. Попробуйте ещё раз.');
    expect(textbox(/Имя персонажа/)).toHaveValue('Мара!');
    expect(button('Сохранить персонажа')).toBeDisabled();

    await user.click(button('Загрузить актуальную версию'));
    await screen.findByDisplayValue('Маяк');
    expect(textbox('Крючок 1')).toHaveValue('Новый крючок');
    expect(screen.queryByText('Запись изменена в другом окне')).not.toBeInTheDocument();
    expect(button('Сохранить персонажа')).toBeEnabled();

    await user.type(textbox(/Имя персонажа/), '!');
    await user.click(button('Сохранить персонажа'));
    await screen.findByText('Изменения сохранены');
    expect(putCalls()).toHaveLength(2);
    expect(String(putCalls()[1]?.[0])).toBe(`${notation}/characters/${characterId}`);
    expect(putBody(1)).toMatchObject({ name: 'Маяк!', version: 5 });
  });

  it('maps 400 field errors from ProblemDetail.errors to character fields and indexed list rows', async () => {
    const user = openPage(
      editorPath,
      editorHandler((_url, method) => {
        if (method === 'PUT') {
          return Response.json(
            {
              title: 'Validation failed',
              status: 400,
              errors: {
                name: 'Имя занято',
                'coreIdentity.goal': 'Слишком общая цель',
                'voiceProfile.favoritePhrases[1]': 'Фраза слишком длинная',
                'sessionState.activeHooks[1]': 'Крючок недопустим',
                version: 'Версия устарела',
              },
            },
            { status: 400 },
          );
        }
        return undefined;
      }),
    );

    await screen.findByDisplayValue('Мара');
    await user.click(button('Добавить фразу'));
    await user.type(textbox('Фраза 2'), 'На здоровье');
    await user.click(button('Добавить крючок'));
    await user.type(textbox('Крючок 2'), 'Тайна');
    await user.click(button('Сохранить персонажа'));

    expect(await screen.findByText('Имя занято')).toBeVisible();
    expect(textbox(/Имя персонажа/)).toHaveAccessibleDescription('Имя занято');
    expect(textbox('Цель')).toHaveAccessibleDescription('Слишком общая цель');
    expect(textbox('Фраза 2')).toHaveAccessibleDescription('Фраза слишком длинная');
    expect(textbox('Крючок 2')).toHaveAccessibleDescription('Крючок недопустим');
    expect(screen.getByText('Версия устарела')).toBeVisible();
  });

  it('deletes a character only after confirmation and returns to the campaign', async () => {
    const confirm = vi
      .spyOn(window, 'confirm')
      .mockReturnValueOnce(false)
      .mockReturnValueOnce(true);
    const user = openPage(
      editorPath,
      editorHandler((url, method) => {
        if (method === 'DELETE' && url.pathname === `${notation}/characters/${characterId}`) {
          return new Response(null, { status: 204 });
        }
        if (method === 'GET' && url.pathname === notation) return Response.json(campaign);
        if (method === 'GET' && url.pathname === `${notation}/lore`) return emptyPage();
        if (method === 'GET' && url.pathname === `${notation}/characters`) return emptyPage();
        return undefined;
      }),
    );

    await screen.findByDisplayValue('Мара');
    await user.click(button('Удалить персонажа'));
    expect(confirm).toHaveBeenCalledTimes(1);
    expect(request.mock.calls.some(([, init]) => init?.method === 'DELETE')).toBe(false);

    await user.click(button('Удалить персонажа'));
    await screen.findByRole('heading', { name: campaign.title });
    const deleteCall = request.mock.calls.find(([, init]) => init?.method === 'DELETE');
    expect(String(deleteCall?.[0])).toBe(`${notation}/characters/${characterId}`);
  });

  it('shows a not-found state for a missing or unowned character and for a missing campaign id', async () => {
    openPage(
      editorPath,
      editorHandler((url, method) => {
        if (method === 'GET' && url.pathname === `${notation}/characters/${characterId}`) {
          return new Response(null, { status: 404 });
        }
        return undefined;
      }),
    );
    expect(await screen.findByRole('heading', { name: 'Персонаж не найден' })).toBeVisible();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Шпаргалка' })).not.toBeInTheDocument();
    expect(window.localStorage.getItem(LAST_CHARACTER_STORAGE_KEY)).toBeNull();
  });

  it('does not call the API when the editor is opened without a valid campaign id', async () => {
    openPage(`/characters/${characterId}`, () => undefined);
    expect(await screen.findByRole('heading', { name: 'Персонаж не найден' })).toBeVisible();
    expect(request).not.toHaveBeenCalled();
    expect(window.localStorage.getItem(LAST_CHARACTER_STORAGE_KEY)).toBeNull();
  });
});
