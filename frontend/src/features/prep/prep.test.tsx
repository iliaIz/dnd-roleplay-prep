import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryHistory, createRouter, RouterProvider } from '@tanstack/react-router';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getGetCurrentUserQueryKey } from '@/api/generated/endpoints';
import type {
  Character,
  CoachFeedback,
  PrepSession,
  RoleplayChallenge,
  TranscriptRequest,
} from '@/api/generated/models';
import { router } from '@/router';
import { formatTranscript, parseTranscript } from './prep-utils';

const campaignId = 'a7e7e0ca-6347-47cb-9e93-eab4fea56f35';
const characterId = '55555555-5555-4555-8555-555555555555';
const sessionId = '11111111-1111-4111-8111-111111111111';
const liveSessionId = '22222222-2222-4222-8222-222222222222';
const challengeId = '33333333-3333-4333-8333-333333333333';
const notation = `/api/v1/campaigns/${campaignId}`;
const charNotation = `${notation}/characters/${characterId}`;
const sessionsPath = `${charNotation}/prep-sessions`;
const challengesPath = `${charNotation}/challenges`;
const prepPath = `/characters/${characterId}/prep?campaignId=${campaignId}`;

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

function makeSession(overrides: Partial<PrepSession> = {}): PrepSession {
  return {
    id: sessionId,
    characterId,
    mode: 'BLITZ',
    status: 'ACTIVE',
    promptVersion: 'blitz_v1',
    attachedLoreIds: [],
    transcript: { schemaVersion: 1, turns: [] },
    sessionAnchors: { schemaVersion: 1, anchors: [] },
    startedAt: '2026-01-01T00:00:00Z',
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

function makeChallenge(overrides: Partial<RoleplayChallenge> = {}): RoleplayChallenge {
  return {
    id: challengeId,
    characterId,
    sourceSessionId: null,
    title: 'Сдержать слово',
    triggerCue: 'Когда давят на страх.',
    status: 'ACTIVE',
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

const request = vi.fn<typeof fetch>();
type Handler = (url: URL, method: string, init?: RequestInit) => Response | undefined;

function emptyPage() {
  return Response.json({ items: [], page: 0, size: 20, total: 0 });
}

function baseHandler(extra?: Handler): Handler {
  return (url, method, init) => {
    const custom = extra?.(url, method, init);
    if (custom) return custom;
    if (method === 'GET' && url.pathname === `${charNotation}`) return Response.json(character);
    if (method === 'GET' && url.pathname === sessionsPath) return emptyPage();
    if (method === 'GET' && url.pathname === challengesPath) return emptyPage();
    return undefined;
  };
}

function openPrepAt(url: string, handler: Handler) {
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

function openPrep(handler: Handler) {
  return openPrepAt(prepPath, handler);
}

function bodyOf<T>(callIndex?: number): T {
  const calls = request.mock.calls.filter(
    ([, init]) => init?.method !== 'GET' && init?.method !== 'HEAD',
  );
  const call = callIndex === undefined ? calls.at(-1) : calls[callIndex];
  return JSON.parse(String(call?.[1]?.body)) as T;
}

function callsTo(method: string, path: string) {
  return request.mock.calls.filter(([input, init]) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    return new URL(raw, 'http://localhost').pathname === path && (init?.method ?? 'GET') === method;
  });
}

afterEach(() => {
  request.mockReset();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

describe('prep transcript parsing', () => {
  it('parses role prefixes, continuation lines and reports empty or malformed input', () => {
    const parsed = parseTranscript(
      'Игрок: Я не отдам карту.\nПродолжаю твёрдо.\n\nДиректор: Тогда говори с клинком.\nplayer: Ладно.',
    );
    expect(parsed.errors).toEqual([]);
    expect(parsed.turns).toEqual([
      { role: 'PLAYER', content: 'Я не отдам карту.\nПродолжаю твёрдо.' },
      { role: 'DIRECTOR', content: 'Тогда говори с клинком.' },
      { role: 'PLAYER', content: 'Ладно.' },
    ]);
    expect(formatTranscript(parsed.turns)).toContain('Игрок: Я не отдам карту.');
    expect(formatTranscript(parsed.turns)).toContain('Директор: Тогда говори с клинком.');

    const broken = parseTranscript('Без роли\nИгрок:\nДиректор: Норм');
    expect(broken.errors).toEqual([
      'Строка 1: начните реплику с «Игрок:» или «Директор:».',
      'Реплика 1: добавьте текст после роли.',
    ]);
    expect(parseTranscript('   ').errors).toEqual([
      'Добавьте хотя бы одну реплику в формате «Игрок: …» или «Директор: …».',
    ]);
  });
});

describe('Prep page', () => {
  it('renders all three prep sections and navigation links', async () => {
    openPrep(baseHandler());

    expect(await screen.findByRole('heading', { name: 'Подготовка: Мара' })).toBeVisible();
    expect(screen.getByRole('region', { name: 'Блиц-настройка' })).toBeVisible();
    expect(screen.getByRole('region', { name: 'Задачки на отыгрыш' })).toBeVisible();
    expect(screen.getByRole('region', { name: 'Разбор транскрипта' })).toBeVisible();
    expect(screen.getByRole('link', { name: 'К персонажу' })).toHaveAttribute(
      'href',
      `/characters/${characterId}?campaignId=${campaignId}`,
    );
    expect(screen.getByRole('link', { name: 'Шпаргалка' })).toHaveAttribute(
      'href',
      `/characters/${characterId}/cheat-sheet?campaignId=${campaignId}`,
    );
    expect(screen.getByRole('link', { name: 'Этюд / Дилемма' })).toHaveAttribute(
      'href',
      `/characters/${characterId}/voice?campaignId=${campaignId}`,
    );
    expect(
      await screen.findByText(
        'Задачек пока нет. Сгенерируйте их здесь или разберите сцену в разделе «Разбор транскрипта».',
      ),
    ).toBeVisible();
    expect(screen.getByRole('textbox', { name: 'Транскрипт сцены' })).toBeVisible();
  });

  it('runs a blitz start, answer and anchors display', async () => {
    const sessions: PrepSession[] = [];
    const started = makeSession({
      transcript: {
        schemaVersion: 1,
        turns: [
          {
            role: 'DIRECTOR',
            content: 'Кто ты, путник?',
            createdAt: '2026-01-01T00:00:00Z',
          },
        ],
      },
    });
    const finished = makeSession({
      status: 'COMPLETED',
      transcript: {
        schemaVersion: 1,
        turns: [
          ...started.transcript.turns,
          {
            role: 'PLAYER',
            content: 'Я Мара из гавани.',
            createdAt: '2026-01-01T00:01:00Z',
          },
          {
            role: 'DIRECTOR',
            content: 'Что ты не отдашь даже под угрозой?',
            createdAt: '2026-01-01T00:02:00Z',
          },
        ],
      },
      sessionAnchors: { schemaVersion: 1, anchors: ['Держит слово', 'Боится тумана'] },
      completedAt: '2026-01-01T00:03:00Z',
    });
    const user = openPrep(
      baseHandler((url, method, init) => {
        if (method === 'GET' && url.pathname === sessionsPath) {
          return Response.json({ items: sessions, page: 0, size: 20, total: sessions.length });
        }
        if (method === 'POST' && url.pathname === `${sessionsPath}/blitz`) {
          sessions.unshift(started);
          return Response.json(started, { status: 201 });
        }
        if (method === 'POST' && url.pathname === `${sessionsPath}/${sessionId}/blitz/turns`) {
          expect(JSON.parse(String(init?.body))).toEqual({ content: 'Я Мара из гавани.' });
          sessions[0] = finished;
          return Response.json(finished);
        }
        return undefined;
      }),
    );

    const blitz = await screen.findByRole('region', { name: 'Блиц-настройка' });
    await user.click(within(blitz).getByRole('button', { name: 'Начать блиц' }));
    expect(await within(blitz).findByText('Кто ты, путник?')).toBeVisible();
    expect(within(blitz).getByText('Статус: Активна')).toBeVisible();

    const answer = within(blitz).getByRole('textbox', { name: 'Ответ персонажа' });
    await user.type(answer, '  Я Мара из гавани.  ');
    await user.click(within(blitz).getByRole('button', { name: 'Ответить' }));

    expect(await within(blitz).findByRole('heading', { name: 'Якоря сессии' })).toBeVisible();
    expect(within(blitz).getByText('Держит слово')).toBeVisible();
    expect(within(blitz).getByText('Боится тумана')).toBeVisible();
    expect(within(blitz).getByText('Статус: Завершена')).toBeVisible();
    expect(within(blitz).getByText('Ответов: 1 из 5–7')).toBeVisible();
    expect(within(blitz).getByRole('button', { name: 'Начать новый блиц' })).toBeVisible();
  });

  it('explains 503 on blitz start and retries, and keeps the answer on 502 with retry', async () => {
    let startCalls = 0;
    let answerCalls = 0;
    const active = makeSession({
      transcript: {
        schemaVersion: 1,
        turns: [
          {
            role: 'DIRECTOR',
            content: 'Кто ты, путник?',
            createdAt: '2026-01-01T00:00:00Z',
          },
        ],
      },
    });
    const next = makeSession({
      transcript: {
        schemaVersion: 1,
        turns: [
          ...active.transcript.turns,
          { role: 'PLAYER', content: 'Я Мара.', createdAt: '2026-01-01T00:01:00Z' },
          { role: 'DIRECTOR', content: 'Зачем ты здесь?', createdAt: '2026-01-01T00:02:00Z' },
        ],
      },
    });
    const sessions: PrepSession[] = [];
    const user = openPrep(
      baseHandler((url, method) => {
        if (method === 'GET' && url.pathname === sessionsPath) {
          return Response.json({ items: sessions, page: 0, size: 20, total: sessions.length });
        }
        if (method === 'POST' && url.pathname === `${sessionsPath}/blitz`) {
          startCalls += 1;
          if (startCalls === 1) {
            return Response.json({ title: 'Service Unavailable', status: 503 }, { status: 503 });
          }
          sessions.unshift(active);
          return Response.json(active, { status: 201 });
        }
        if (method === 'POST' && url.pathname === `${sessionsPath}/${sessionId}/blitz/turns`) {
          answerCalls += 1;
          if (answerCalls === 1) {
            return Response.json({ title: 'Bad Gateway', status: 502 }, { status: 502 });
          }
          return Response.json(next);
        }
        return undefined;
      }),
    );

    const blitz = await screen.findByRole('region', { name: 'Блиц-настройка' });
    await user.click(within(blitz).getByRole('button', { name: 'Начать блиц' }));
    expect(await within(blitz).findByRole('alert')).toHaveTextContent(
      'ИИ сейчас недоступен: не настроен ключ Gemini',
    );
    await user.click(within(blitz).getByRole('button', { name: 'Повторить' }));
    expect(await within(blitz).findByText('Кто ты, путник?')).toBeVisible();
    expect(startCalls).toBe(2);

    const answer = within(blitz).getByRole('textbox', { name: 'Ответ персонажа' });
    await user.type(answer, 'Я Мара.');
    await user.click(within(blitz).getByRole('button', { name: 'Ответить' }));
    expect(await within(blitz).findByRole('alert')).toHaveTextContent(
      'ИИ вернул некорректный ответ. Попробуйте ещё раз.',
    );
    expect(answer).toHaveValue('Я Мара.');
    await user.click(within(blitz).getByRole('button', { name: 'Повторить' }));
    expect(await within(blitz).findByText('Зачем ты здесь?')).toBeVisible();
    expect(answerCalls).toBe(2);
  });

  it('lists and updates challenge statuses and generates new challenges', async () => {
    const first = makeChallenge();
    const generated = [
      makeChallenge({
        id: '44444444-4444-4444-8444-444444444444',
        title: 'Защитить гавань',
        triggerCue: 'Когда туман подступает.',
      }),
      makeChallenge({
        id: '55555555-5555-4555-8555-555555555556',
        title: 'Не выдать тайну',
        triggerCue: 'Когда спрашивают о брате.',
      }),
    ];
    let challenges: RoleplayChallenge[] = [first];
    let generateCalls = 0;
    const user = openPrep(
      baseHandler((url, method, init) => {
        if (method === 'GET' && url.pathname === challengesPath) {
          return Response.json({
            items: challenges,
            page: 0,
            size: 20,
            total: challenges.length,
          });
        }
        if (method === 'PUT' && url.pathname === `${challengesPath}/${first.id}`) {
          const body = JSON.parse(String(init?.body)) as { status: RoleplayChallenge['status'] };
          challenges = challenges.map((item) =>
            item.id === first.id ? { ...item, status: body.status } : item,
          );
          return Response.json(challenges.find((item) => item.id === first.id));
        }
        if (method === 'POST' && url.pathname === `${challengesPath}/generate`) {
          generateCalls += 1;
          if (generateCalls === 1) {
            return Response.json({ title: 'Service Unavailable', status: 503 }, { status: 503 });
          }
          challenges = [...generated, ...challenges];
          return Response.json({ sessionId, challenges: generated }, { status: 201 });
        }
        return undefined;
      }),
    );

    const section = await screen.findByRole('region', { name: 'Задачки на отыгрыш' });
    expect(await within(section).findByText('Сдержать слово')).toBeVisible();
    const status = within(section).getByRole('combobox', {
      name: 'Статус задачки «Сдержать слово»',
    });
    expect(status).toHaveValue('ACTIVE');
    fireEvent.change(status, { target: { value: 'COMPLETED' } });
    await waitFor(() => expect(status).toHaveValue('COMPLETED'));
    expect(bodyOf<{ status: string }>()).toEqual({ status: 'COMPLETED' });
    expect(within(section).getByText('Выполнена', { selector: 'span' })).toBeVisible();

    await user.click(within(section).getByRole('button', { name: 'Сгенерировать задачки' }));
    expect(await within(section).findByRole('alert')).toHaveTextContent(
      'ИИ сейчас недоступен: не настроен ключ Gemini',
    );
    await user.click(within(section).getByRole('button', { name: 'Повторить' }));
    expect(await within(section).findByText('Защитить гавань')).toBeVisible();
    expect(within(section).getByText('Не выдать тайну')).toBeVisible();
    expect(generateCalls).toBe(2);
    expect(callsTo('POST', `${challengesPath}/generate`)).toHaveLength(2);
  });

  it('saves a live scene transcript, starts analysis, polls to completion and shows feedback', async () => {
    const turns = [
      { role: 'PLAYER' as const, content: 'Я не отдам тебе карту.' },
      { role: 'DIRECTOR' as const, content: 'Тогда говори с клинком.' },
      { role: 'PLAYER' as const, content: 'Ладно, забирай.' },
    ];
    const active = makeSession({
      id: liveSessionId,
      mode: 'LIVE_SCENE',
      promptVersion: 'post_scene_director_v1',
      transcript: {
        schemaVersion: 1,
        turns: turns.map((turn, index) => ({
          ...turn,
          createdAt: `2026-01-01T00:0${index}:00Z`,
        })),
      },
    });
    const analyzing = { ...active, status: 'ANALYZING' as const };
    const feedback: CoachFeedback = {
      schemaVersion: 1,
      inCharacterHits: [
        { quote: 'Я не отдам тебе карту.', trait: 'Верность', explanation: 'Держит слово.' },
      ],
      outOfCharacterBreaks: [
        {
          quote: 'Ладно, забирай.',
          violatedRule: 'Не сдаётся без боя',
          alternativeLine: 'Попробуй отнять.',
          explanation: 'Слишком быстро уступила.',
        },
      ],
      suggestedStateUpdates: {
        emotionalTone: 'Решительно',
        activeHooks: ['Долг гильдии'],
      },
      newChallenges: [{ title: 'Сдержать слово', triggerCue: 'Когда давят на страх.' }],
    };
    const completed: PrepSession = {
      ...active,
      status: 'COMPLETED',
      coachFeedback: feedback,
      completedAt: '2026-01-01T00:10:00Z',
    };
    const sessions: PrepSession[] = [];
    let pollCalls = 0;
    const user = openPrep(
      baseHandler((url, method, init) => {
        if (method === 'GET' && url.pathname === sessionsPath) {
          return Response.json({ items: sessions, page: 0, size: 20, total: sessions.length });
        }
        if (method === 'GET' && url.pathname === `${sessionsPath}/${liveSessionId}`) {
          pollCalls += 1;
          return Response.json(pollCalls === 1 ? analyzing : completed);
        }
        if (method === 'POST' && url.pathname === `${sessionsPath}/live-scene`) {
          const body = JSON.parse(String(init?.body)) as TranscriptRequest;
          expect(body).toEqual({ turns });
          sessions.unshift(active);
          return Response.json(active, { status: 201 });
        }
        if (method === 'PUT' && url.pathname === `${sessionsPath}/${liveSessionId}/transcript`) {
          return Response.json(active);
        }
        if (method === 'POST' && url.pathname === `${sessionsPath}/${liveSessionId}/analyze`) {
          sessions[0] = analyzing;
          return Response.json(analyzing, { status: 202 });
        }
        return undefined;
      }),
    );

    const section = await screen.findByRole('region', { name: 'Разбор транскрипта' });
    const textarea = within(section).getByRole('textbox', { name: 'Транскрипт сцены' });
    await user.type(textarea, 'Игрок: Я не отдам тебе карту.');
    await user.type(textarea, '{enter}Директор: Тогда говори с клинком.');
    await user.type(textarea, '{enter}Игрок: Ладно, забирай.');
    await user.click(within(section).getByRole('button', { name: 'Сохранить транскрипт' }));
    expect(await within(section).findByText('Транскрипт сохранён')).toBeVisible();
    expect(callsTo('POST', `${sessionsPath}/live-scene`)).toHaveLength(1);

    await user.click(within(section).getByRole('button', { name: 'Запустить разбор' }));
    expect(await within(section).findByText('Идёт разбор транскрипта…')).toBeVisible();

    expect(
      await within(section).findByRole(
        'heading',
        { name: 'Подтверждённые черты' },
        { timeout: 5000 },
      ),
    ).toBeVisible();
    expect(await within(section).findByText('«Я не отдам тебе карту.»')).toBeVisible();
    expect(within(section).getByText('Черта: Верность')).toBeVisible();
    expect(within(section).getByText('«Ладно, забирай.»')).toBeVisible();
    expect(within(section).getByText('Нарушенное правило: Не сдаётся без боя')).toBeVisible();
    expect(within(section).getByText('Альтернативная реплика: «Попробуй отнять.»')).toBeVisible();
    expect(within(section).getByText('Эмоциональный тон: Решительно')).toBeVisible();
    expect(within(section).getByText('Долг гильдии')).toBeVisible();
    expect(within(section).getByText('Сдержать слово')).toBeVisible();
    expect(pollCalls).toBeGreaterThanOrEqual(2);

    await user.click(within(section).getByRole('button', { name: 'Новая сцена' }));
    expect(within(section).getByRole('textbox', { name: 'Транскрипт сцены' })).toHaveValue('');
  });

  it('validates the draft, replaces an active transcript and handles 503 on analyze with retry', async () => {
    const active = makeSession({
      id: liveSessionId,
      mode: 'LIVE_SCENE',
      promptVersion: 'post_scene_director_v1',
      transcript: {
        schemaVersion: 1,
        turns: [{ role: 'PLAYER', content: 'Старая реплика.', createdAt: '2026-01-01T00:00:00Z' }],
      },
    });
    const updated = makeSession({
      ...active,
      transcript: {
        schemaVersion: 1,
        turns: [
          { role: 'PLAYER', content: 'Новая реплика.', createdAt: '2026-01-01T00:00:00Z' },
          { role: 'DIRECTOR', content: 'Ответ режиссёра.', createdAt: '2026-01-01T00:01:00Z' },
        ],
      },
    });
    let analyzeCalls = 0;
    const user = openPrep(
      baseHandler((url, method, init) => {
        if (method === 'GET' && url.pathname === sessionsPath) {
          return Response.json({ items: [active], page: 0, size: 20, total: 1 });
        }
        if (method === 'PUT' && url.pathname === `${sessionsPath}/${liveSessionId}/transcript`) {
          expect(JSON.parse(String(init?.body))).toEqual({
            turns: [
              { role: 'PLAYER', content: 'Новая реплика.' },
              { role: 'DIRECTOR', content: 'Ответ режиссёра.' },
            ],
          });
          return Response.json(updated);
        }
        if (method === 'POST' && url.pathname === `${sessionsPath}/${liveSessionId}/analyze`) {
          analyzeCalls += 1;
          if (analyzeCalls === 1) {
            return Response.json({ title: 'Service Unavailable', status: 503 }, { status: 503 });
          }
          return Response.json({ ...updated, status: 'ANALYZING' }, { status: 202 });
        }
        if (method === 'GET' && url.pathname === `${sessionsPath}/${liveSessionId}`) {
          return Response.json({ ...updated, status: 'ANALYZING' });
        }
        return undefined;
      }),
    );

    const section = await screen.findByRole('region', { name: 'Разбор транскрипта' });
    const textarea = await within(section).findByDisplayValue('Игрок: Старая реплика.');
    expect(textarea).toHaveValue('Игрок: Старая реплика.');

    await user.clear(textarea);
    await user.type(textarea, 'Без роли');
    await user.click(within(section).getByRole('button', { name: 'Сохранить транскрипт' }));
    expect(await within(section).findByRole('alert')).toHaveTextContent(
      'Строка 1: начните реплику с «Игрок:» или «Директор:».',
    );
    expect(callsTo('PUT', `${sessionsPath}/${liveSessionId}/transcript`)).toHaveLength(0);

    await user.clear(textarea);
    await user.type(textarea, 'Игрок: Новая реплика.');
    await user.type(textarea, '{enter}Директор: Ответ режиссёра.');
    await user.click(within(section).getByRole('button', { name: 'Сохранить транскрипт' }));
    expect(await within(section).findByText('Транскрипт сохранён')).toBeVisible();
    expect(callsTo('PUT', `${sessionsPath}/${liveSessionId}/transcript`)).toHaveLength(1);

    await user.click(within(section).getByRole('button', { name: 'Запустить разбор' }));
    expect(await within(section).findByRole('alert')).toHaveTextContent(
      'ИИ сейчас недоступен: не настроен ключ Gemini',
    );
    await user.click(within(section).getByRole('button', { name: 'Повторить' }));
    await waitFor(() => expect(analyzeCalls).toBe(2));
    expect(await within(section).findByText('Идёт разбор транскрипта…')).toBeVisible();
  });

  it('shows a not-found state without loading prep data when the campaign id is missing', async () => {
    openPrepAt(`/characters/${characterId}/prep`, () => undefined);
    expect(await screen.findByRole('heading', { name: 'Персонаж не найден' })).toBeVisible();
    expect(request).not.toHaveBeenCalled();
    expect(screen.queryByRole('region', { name: 'Блиц-настройка' })).not.toBeInTheDocument();
  });
});
