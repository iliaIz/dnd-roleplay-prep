import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryHistory, createRouter, RouterProvider } from '@tanstack/react-router';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getGetCurrentUserQueryKey } from '@/api/generated/endpoints';
import type { Character, CheatSheet } from '@/api/generated/models';
import { LAST_CHARACTER_STORAGE_KEY } from '@/features/characters/character-utils';
import { router } from '@/router';

const campaignId = 'a7e7e0ca-6347-47cb-9e93-eab4fea56f35';
const characterId = '55555555-5555-4555-8555-555555555555';
const cheatSheetPath = `/characters/${characterId}/cheat-sheet`;

const character: Character = {
  id: characterId,
  campaignId,
  name: 'Мара',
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
  version: 1,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-02T00:00:00Z',
};

const sheet: CheatSheet = {
  character,
  campaign: {
    id: campaignId,
    title: 'Побережье',
    tone: 'Сказка',
    worldLaws: { schemaVersion: 1, laws: [], taboos: [], atmosphere: '' },
  },
  pinnedLore: [],
  activeChallenges: [],
};

const request = vi.fn<typeof fetch>();

function openPage(url: string, handler?: (url: URL, method: string) => Response | undefined) {
  vi.stubGlobal('scrollTo', vi.fn());
  request.mockImplementation(async (input, init) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const parsed = new URL(raw, 'http://localhost');
    const custom = handler?.(parsed, (init?.method ?? 'GET').toUpperCase());
    if (custom) return custom;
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
  return userEvent.setup();
}

afterEach(() => {
  request.mockReset();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

describe('Home page', () => {
  it('links all prep modes to /campaigns without a last character and has no "Скоро" badge', async () => {
    openPage('/');

    expect(await screen.findByRole('heading', { name: 'С возвращением, Игрок' })).toBeVisible();
    expect(screen.getByRole('link', { name: /Шпаргалка перед игрой/ })).toHaveAttribute(
      'href',
      '/campaigns',
    );
    expect(screen.queryByText('Скоро')).not.toBeInTheDocument();
    expect(screen.queryByText(/Голосовые режимы появятся/)).not.toBeInTheDocument();
    expect(screen.getByText(/голосовые этюды/)).toBeVisible();
    for (const title of ['Блиц-настройка', 'Этюд / Дилемма', 'Задачки на отыгрыш']) {
      const item = screen.getByRole('heading', { name: title }).closest('li') as HTMLElement;
      expect(item).not.toBeNull();
      expect(within(item).queryByText('Скоро')).not.toBeInTheDocument();
      expect(within(item).getByText('Выбрать персонажа')).toBeVisible();
      expect(within(item).getByRole('link')).toHaveAttribute('href', '/campaigns');
    }
  });

  it('links blitz and challenges to prep and the voice mode to the voice page for the last character', async () => {
    window.localStorage.setItem(
      LAST_CHARACTER_STORAGE_KEY,
      JSON.stringify({ campaignId, characterId }),
    );
    openPage('/');

    expect(await screen.findByRole('heading', { name: 'С возвращением, Игрок' })).toBeVisible();
    const expectedHref = `/characters/${characterId}/prep?campaignId=${campaignId}`;
    for (const title of ['Блиц-настройка', 'Задачки на отыгрыш']) {
      const item = screen.getByRole('heading', { name: title }).closest('li') as HTMLElement;
      expect(within(item).getByText('Открыть подготовку')).toBeVisible();
      expect(within(item).getByRole('link')).toHaveAttribute('href', expectedHref);
    }
    const voiceItem = screen
      .getByRole('heading', { name: 'Этюд / Дилемма' })
      .closest('li') as HTMLElement;
    expect(within(voiceItem).getByText('Открыть голосовую сцену')).toBeVisible();
    expect(within(voiceItem).getByRole('link')).toHaveAttribute(
      'href',
      `/characters/${characterId}/voice?campaignId=${campaignId}`,
    );
    expect(screen.queryByText('Скоро')).not.toBeInTheDocument();
  });

  it('falls back to /campaigns when the stored last character is malformed', async () => {
    window.localStorage.setItem(LAST_CHARACTER_STORAGE_KEY, '{"campaignId":"oops"}');
    openPage('/');

    expect(await screen.findByRole('heading', { name: 'С возвращением, Игрок' })).toBeVisible();
    expect(screen.getByRole('link', { name: /Шпаргалка перед игрой/ })).toHaveAttribute(
      'href',
      '/campaigns',
    );
  });

  it('links the cheat-sheet card to the last opened character and opens the cheat sheet', async () => {
    window.localStorage.setItem(
      LAST_CHARACTER_STORAGE_KEY,
      JSON.stringify({ campaignId, characterId }),
    );
    const user = openPage('/', (url, method) => {
      if (
        method === 'GET' &&
        url.pathname === `/api/v1/campaigns/${campaignId}/characters/${characterId}/cheat-sheet`
      ) {
        return Response.json(sheet);
      }
      return undefined;
    });

    const link = await screen.findByRole('link', { name: /Шпаргалка перед игрой/ });
    expect(link).toHaveAttribute('href', `${cheatSheetPath}?campaignId=${campaignId}`);
    await user.click(link);
    expect(await screen.findByRole('heading', { name: 'Шпаргалка: Мара' })).toBeVisible();
  });

  it('remembers the character pair when the editor is opened and updates the home card', async () => {
    const user = openPage(`/characters/${characterId}?campaignId=${campaignId}`, (url, method) => {
      if (
        method === 'GET' &&
        url.pathname === `/api/v1/campaigns/${campaignId}/characters/${characterId}`
      ) {
        return Response.json(character);
      }
      return undefined;
    });

    expect(await screen.findByDisplayValue('Мара')).toBeVisible();
    expect(JSON.parse(window.localStorage.getItem(LAST_CHARACTER_STORAGE_KEY) ?? 'null')).toEqual({
      campaignId,
      characterId,
    });

    await user.click(screen.getByRole('link', { name: 'Tabletop Prep' }));
    expect(await screen.findByRole('heading', { name: 'С возвращением, Игрок' })).toBeVisible();
    expect(screen.getByRole('link', { name: /Шпаргалка перед игрой/ })).toHaveAttribute(
      'href',
      `${cheatSheetPath}?campaignId=${campaignId}`,
    );
  });
});
