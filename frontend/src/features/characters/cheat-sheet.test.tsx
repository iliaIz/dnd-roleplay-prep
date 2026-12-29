import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryHistory, createRouter, RouterProvider } from '@tanstack/react-router';
import { render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getGetCurrentUserQueryKey } from '@/api/generated/endpoints';
import type { Character, CheatSheet, LoreEntry, RoleplayChallenge } from '@/api/generated/models';
import { LoreEntryType } from '@/api/generated/models';
import { router } from '@/router';
import { LAST_CHARACTER_STORAGE_KEY } from './character-utils';

const campaignId = 'a7e7e0ca-6347-47cb-9e93-eab4fea56f35';
const characterId = '55555555-5555-4555-8555-555555555555';
const loreId = '77777777-7777-4777-8777-777777777777';
const notation = `/api/v1/campaigns/${campaignId}/characters/${characterId}/cheat-sheet`;
const cheatSheetPath = `/characters/${characterId}/cheat-sheet?campaignId=${campaignId}`;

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

const pinnedLore: LoreEntry = {
  id: loreId,
  campaignId,
  entryType: LoreEntryType.LOCATION,
  title: 'Старый маяк',
  content: 'Светит даже в туман.',
  tags: ['гавань', 'маяк'],
  pinned: true,
  version: 2,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-03T00:00:00Z',
};

const sheet: CheatSheet = {
  character,
  campaign: {
    id: campaignId,
    title: 'Побережье',
    tone: 'Сказка',
    worldLaws: {
      schemaVersion: 1,
      laws: ['Прилив в полночь'],
      taboos: ['Огонь'],
      atmosphere: 'Туман над гаванью',
    },
  },
  pinnedLore: [pinnedLore],
  activeChallenges: [],
};

const challenge: RoleplayChallenge = {
  id: '33333333-3333-4333-8333-333333333333',
  characterId,
  sourceSessionId: null,
  title: 'Сдержать слово',
  triggerCue: 'Когда давят на страх.',
  status: 'ACTIVE',
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-02T00:00:00Z',
};

const request = vi.fn<typeof fetch>();

function openPage(url: string, handler: (url: URL, method: string) => Response | undefined) {
  vi.stubGlobal('scrollTo', vi.fn());
  request.mockImplementation(async (input, init) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const parsed = new URL(raw, 'http://localhost');
    const response = handler(parsed, (init?.method ?? 'GET').toUpperCase());
    if (response) return response;
    throw new Error(`Unexpected request: ${parsed.pathname}${parsed.search}`);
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
}

afterEach(() => {
  request.mockReset();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

describe('Cheat sheet', () => {
  it('renders all character blocks, the campaign summary, pinned lore and empty challenges read-only', async () => {
    openPage(cheatSheetPath, (url, method) => {
      if (method === 'GET' && url.pathname === notation) return Response.json(sheet);
      return undefined;
    });

    expect(await screen.findByRole('heading', { name: 'Шпаргалка: Мара' })).toBeVisible();

    const core = screen.getByRole('region', { name: 'Ядро личности' });
    expect(within(core).getByText('Найти брата')).toBeVisible();
    expect(within(core).getByText('Предательство')).toBeVisible();
    expect(within(core).getByText('Не бросаю своих')).toBeVisible();
    expect(within(core).getByText('Одиночество')).toBeVisible();
    expect(within(core).getByText('Контроль')).toBeVisible();

    const voice = screen.getByRole('region', { name: 'Голос персонажа' });
    expect(within(voice).getByText('Неспешно')).toBeVisible();
    expect(within(voice).getByText('Спокойно')).toBeVisible();
    expect(within(voice).getByText('Хм')).toBeVisible();
    expect(within(voice).getByText('Потирает подбородок')).toBeVisible();

    const session = screen.getByRole('region', { name: 'Состояние сессии' });
    expect(within(session).getByText('Настороженно')).toBeVisible();
    expect(within(session).getByText('Долг гильдии')).toBeVisible();

    const campaign = screen.getByRole('region', { name: 'Сводка кампании' });
    expect(within(campaign).getByText('Побережье')).toBeVisible();
    expect(within(campaign).getByText('Сказка')).toBeVisible();
    expect(within(campaign).getByText('Прилив в полночь')).toBeVisible();
    expect(within(campaign).getByText('Огонь')).toBeVisible();
    expect(within(campaign).getByText('Туман над гаванью')).toBeVisible();

    const lore = screen.getByRole('region', { name: 'Закреплённый лор' });
    expect(within(lore).getByRole('heading', { name: 'Старый маяк' })).toBeVisible();
    expect(within(lore).getByText('Локация')).toBeVisible();
    expect(within(lore).getByText('Закреплено')).toBeVisible();
    expect(within(lore).getByText('#гавань')).toBeVisible();
    expect(within(lore).getByText('#маяк')).toBeVisible();
    expect(within(lore).getByText('Светит даже в туман.')).toBeVisible();

    const challenges = screen.getByRole('region', { name: 'Задачки на отыгрыш' });
    expect(within(challenges).getByText('Активных задачек пока нет')).toBeVisible();

    expect(screen.getByRole('link', { name: 'Редактировать персонажа' })).toHaveAttribute(
      'href',
      `/characters/${characterId}?campaignId=${campaignId}`,
    );
    expect(screen.getByRole('link', { name: 'Подготовка к игре' })).toHaveAttribute(
      'href',
      `/characters/${characterId}/prep?campaignId=${campaignId}`,
    );
    expect(within(challenges).getByRole('link', { name: 'Перейти к подготовке' })).toHaveAttribute(
      'href',
      `/characters/${characterId}/prep?campaignId=${campaignId}`,
    );
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'К кампании' })).toHaveAttribute(
      'href',
      `/campaigns/${campaignId}`,
    );
    expect(JSON.parse(window.localStorage.getItem(LAST_CHARACTER_STORAGE_KEY) ?? 'null')).toEqual({
      campaignId,
      characterId,
    });
  });

  it('shows active roleplay challenges with status labels', async () => {
    const sheetWithChallenge: CheatSheet = { ...sheet, activeChallenges: [challenge] };
    openPage(cheatSheetPath, (url, method) => {
      if (method === 'GET' && url.pathname === notation) return Response.json(sheetWithChallenge);
      return undefined;
    });

    expect(await screen.findByRole('heading', { name: 'Шпаргалка: Мара' })).toBeVisible();
    const challenges = screen.getByRole('region', { name: 'Задачки на отыгрыш' });
    expect(within(challenges).getByRole('heading', { name: 'Сдержать слово' })).toBeVisible();
    expect(within(challenges).getByText('Когда давят на страх.')).toBeVisible();
    expect(within(challenges).getByText('Активна')).toBeVisible();
    expect(within(challenges).queryByText('Активных задачек пока нет')).not.toBeInTheDocument();
  });

  it('shows a not-found state for a missing or unowned character', async () => {
    openPage(cheatSheetPath, (url, method) => {
      if (method === 'GET' && url.pathname === notation) return new Response(null, { status: 404 });
      return undefined;
    });

    expect(await screen.findByRole('heading', { name: 'Шпаргалка не найдена' })).toBeVisible();
    expect(screen.queryByRole('region', { name: 'Ядро личности' })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Редактировать персонажа' })).not.toBeInTheDocument();
    expect(window.localStorage.getItem(LAST_CHARACTER_STORAGE_KEY)).toBeNull();
  });

  it('does not call the API when the cheat sheet is opened without a valid campaign id', async () => {
    openPage(`/characters/${characterId}/cheat-sheet`, () => undefined);

    expect(await screen.findByRole('heading', { name: 'Шпаргалка не найдена' })).toBeVisible();
    expect(request).not.toHaveBeenCalled();
    expect(window.localStorage.getItem(LAST_CHARACTER_STORAGE_KEY)).toBeNull();
  });
});
