import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryHistory, createRouter, RouterProvider } from '@tanstack/react-router';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getGetCurrentUserQueryKey } from '@/api/generated/endpoints';
import type { Character, CoachFeedback, PrepSession } from '@/api/generated/models';
import { resetAudioSession, useAudioSessionStore } from '@/lib/audio/audio-session-store';
import { router } from '@/router';
import { EMPTY_TRANSCRIPT_MESSAGE } from './voice-utils';

const campaignId = 'a7e7e0ca-6347-47cb-9e93-eab4fea56f35';
const characterId = '55555555-5555-4555-8555-555555555555';
const sessionId = '22222222-2222-4222-8222-222222222222';
const notation = `/api/v1/campaigns/${campaignId}`;
const charNotation = `${notation}/characters/${characterId}`;
const sessionsPath = `${charNotation}/prep-sessions`;
const voiceCreatePath = `${sessionsPath}/live-scene/voice`;
const sessionPath = `${sessionsPath}/${sessionId}`;
const voicePagePath = `/characters/${characterId}/voice?campaignId=${campaignId}`;

const character: Character = {
  id: characterId,
  campaignId,
  name: 'Мара',
  archetype: 'Наёмница',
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

function makeSession(overrides: Partial<PrepSession> = {}): PrepSession {
  return {
    id: sessionId,
    characterId,
    mode: 'LIVE_SCENE',
    status: 'ACTIVE',
    promptVersion: 'live_scene_v1',
    attachedLoreIds: [],
    transcript: { schemaVersion: 1, turns: [] },
    sessionAnchors: { schemaVersion: 1, anchors: [] },
    startedAt: '2026-01-01T00:00:00Z',
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

const feedback: CoachFeedback = {
  schemaVersion: 1,
  inCharacterHits: [
    { quote: 'Я не отдам тебе карту.', trait: 'Верность', explanation: 'Держит слово.' },
  ],
  outOfCharacterBreaks: [],
  suggestedStateUpdates: { emotionalTone: 'Решительно', activeHooks: [] },
  newChallenges: [],
};

class FakeMessagePort {
  onmessage: ((event: { data: unknown }) => void) | null = null;
  posted: Array<{ data: unknown }> = [];

  postMessage(data: unknown): void {
    this.posted.push({ data });
  }

  emit(data: unknown): void {
    this.onmessage?.({ data });
  }
}

class FakeAudioWorkletNode {
  static instances: FakeAudioWorkletNode[] = [];

  readonly port = new FakeMessagePort();
  disconnected = false;

  constructor(
    readonly context: unknown,
    readonly name: string,
    readonly options?: unknown,
  ) {
    FakeAudioWorkletNode.instances.push(this);
  }

  connect(destination: unknown): unknown {
    return destination;
  }

  disconnect(): void {
    this.disconnected = true;
  }

  static reset(): void {
    FakeAudioWorkletNode.instances = [];
  }

  static byName(name: string): FakeAudioWorkletNode {
    const node = FakeAudioWorkletNode.instances.find((item) => item.name === name);
    if (!node) {
      throw new Error(`No AudioWorkletNode named ${name}`);
    }
    return node;
  }
}

class FakeMediaStreamSource {
  disconnected = false;

  constructor(readonly stream: unknown) {}

  connect(): void {}

  disconnect(): void {
    this.disconnected = true;
  }
}

interface FakeGainNode {
  gain: { value: number };
  disconnected: boolean;
  connect: (destination: unknown) => void;
  disconnect: () => void;
}

class FakeAudioContext {
  static instances: FakeAudioContext[] = [];

  readonly destination = { name: 'destination' };
  readonly audioWorklet: { modules: string[]; addModule: (url: string) => Promise<void> };
  state: 'suspended' | 'running' | 'closed' = 'suspended';

  constructor() {
    FakeAudioContext.instances.push(this);
    this.audioWorklet = {
      modules: [],
      addModule: async (url: string) => {
        this.audioWorklet.modules.push(url);
      },
    };
  }

  async resume(): Promise<void> {
    this.state = 'running';
  }

  async close(): Promise<void> {
    this.state = 'closed';
  }

  createMediaStreamSource(stream: unknown): FakeMediaStreamSource {
    return new FakeMediaStreamSource(stream);
  }

  createGain(): FakeGainNode {
    const gain: FakeGainNode = {
      gain: { value: 1 },
      disconnected: false,
      connect: (destination: unknown) => {
        void destination;
      },
      disconnect: () => {
        gain.disconnected = true;
      },
    };
    return gain;
  }

  static reset(): void {
    FakeAudioContext.instances = [];
  }
}

interface FakeTrack {
  kind: string;
  readyState: string;
  stop: ReturnType<typeof vi.fn>;
}

interface FakeStream {
  getTracks: () => FakeTrack[];
}

function createFakeStream(): FakeStream {
  const track: FakeTrack = { kind: 'audio', readyState: 'live', stop: vi.fn() };
  return { getTracks: () => [track] };
}

interface FakeCloseEvent {
  code: number;
  reason: string;
  wasClean: boolean;
}

class FakeWebSocket {
  static readonly CONNECTING = 0;
  static readonly OPEN = 1;
  static readonly CLOSED = 3;
  static instances: FakeWebSocket[] = [];
  static mode: 'open' | 'fail' = 'open';
  static failCode = 1006;

  readonly url: string;
  readyState = FakeWebSocket.CONNECTING;
  binaryType = 'blob';
  sent: Array<string | ArrayBuffer> = [];
  closedWith: { code?: number; reason?: string } | null = null;
  onopen: ((event?: unknown) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onerror: ((event?: unknown) => void) | null = null;
  onclose: ((event: FakeCloseEvent) => void) | null = null;

  constructor(url: string) {
    this.url = url;
    FakeWebSocket.instances.push(this);
    queueMicrotask(() => {
      if (FakeWebSocket.mode === 'fail') {
        this.readyState = FakeWebSocket.CLOSED;
        this.onerror?.();
        this.onclose?.({ code: FakeWebSocket.failCode, reason: '', wasClean: false });
        return;
      }
      if (this.readyState !== FakeWebSocket.CONNECTING) {
        return;
      }
      this.readyState = FakeWebSocket.OPEN;
      this.onopen?.();
    });
  }

  send(data: string | ArrayBuffer): void {
    if (this.readyState !== FakeWebSocket.OPEN) {
      throw new Error('WebSocket is not open');
    }
    this.sent.push(data);
  }

  close(code = 1000, reason = ''): void {
    if (this.readyState === FakeWebSocket.CLOSED) {
      return;
    }
    this.closedWith = { code, reason };
    this.readyState = FakeWebSocket.CLOSED;
    this.onclose?.({ code, reason, wasClean: true });
  }

  serverSend(data: unknown): void {
    this.onmessage?.({ data });
  }

  serverClose(code = 1000, reason = ''): void {
    this.readyState = FakeWebSocket.CLOSED;
    this.onclose?.({ code, reason, wasClean: code === 1000 });
  }

  sentText(): string[] {
    return this.sent.filter((item): item is string => typeof item === 'string');
  }

  static reset(): void {
    FakeWebSocket.instances = [];
    FakeWebSocket.mode = 'open';
    FakeWebSocket.failCode = 1006;
  }
}

let getUserMedia: ReturnType<typeof vi.fn>;

beforeEach(() => {
  FakeWebSocket.reset();
  FakeAudioWorkletNode.reset();
  FakeAudioContext.reset();
  resetAudioSession();
  getUserMedia = vi.fn(async () => createFakeStream());
  Object.defineProperty(navigator, 'mediaDevices', {
    value: { getUserMedia },
    configurable: true,
  });
  vi.stubGlobal('WebSocket', FakeWebSocket);
  vi.stubGlobal('AudioContext', FakeAudioContext);
  vi.stubGlobal('AudioWorkletNode', FakeAudioWorkletNode);
});

afterEach(() => {
  resetAudioSession();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

const request = vi.fn<typeof fetch>();
type Handler = (url: URL, method: string, init?: RequestInit) => Response | undefined;

function openVoice(handler: Handler, url = voicePagePath) {
  vi.stubGlobal('scrollTo', vi.fn());
  request.mockImplementation(async (input, init) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const parsed = new URL(raw, 'http://localhost');
    const method = (init?.method ?? 'GET').toUpperCase();
    if (method === 'GET' && parsed.pathname === charNotation) {
      return Response.json(character);
    }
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

function createHandler(extra?: Handler): Handler {
  return (url, method, init) => {
    if (method === 'POST' && url.pathname === voiceCreatePath) {
      return Response.json(makeSession(), { status: 201 });
    }
    return extra?.(url, method, init);
  };
}

function callsTo(method: string, path: string) {
  return request.mock.calls.filter(([input, init]) => {
    const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    return new URL(raw, 'http://localhost').pathname === path && (init?.method ?? 'GET') === method;
  });
}

async function startScene(user: ReturnType<typeof userEvent.setup>): Promise<FakeWebSocket> {
  await user.click(await screen.findByRole('button', { name: 'Начать сцену' }));
  await waitFor(() => expect(FakeWebSocket.instances).toHaveLength(1));
  await screen.findByRole('heading', { name: 'Голосовая сцена' });
  return FakeWebSocket.instances[0] as FakeWebSocket;
}

function sentPayloads(socket: FakeWebSocket): Array<Record<string, unknown>> {
  return socket.sentText().map((raw) => JSON.parse(raw) as Record<string, unknown>);
}

describe('Voice page', () => {
  it('opens directly from a link and shows the start screen', async () => {
    openVoice(createHandler());

    expect(await screen.findByRole('heading', { name: 'Голосовая сцена: Мара' })).toBeVisible();
    expect(screen.getByRole('heading', { name: 'Этюд / Дилемма' })).toBeVisible();
    expect(screen.getByRole('button', { name: 'Начать сцену' })).toBeVisible();
    expect(screen.getByRole('link', { name: 'К персонажу' })).toHaveAttribute(
      'href',
      `/characters/${characterId}?campaignId=${campaignId}`,
    );
    expect(screen.getByRole('link', { name: 'Подготовка' })).toHaveAttribute(
      'href',
      `/characters/${characterId}/prep?campaignId=${campaignId}`,
    );
  });

  it('shows a not-found state without API calls when campaignId is missing', async () => {
    openVoice(createHandler(), `/characters/${characterId}/voice`);

    expect(await screen.findByRole('heading', { name: 'Персонаж не найден' })).toBeVisible();
    expect(request).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Начать сцену' })).not.toBeInTheDocument();
  });

  it.each([
    [401, /Сессия истекла/],
    [404, /Персонаж или кампания не найдены/],
    [409, /уже запущена/],
    [429, /Слишком много запросов/],
    [503, /не настроен ключ Gemini/],
  ])('explains a %i response from createVoiceScene and allows a retry', async (status, pattern) => {
    const user = openVoice((url, method) => {
      if (method === 'POST' && url.pathname === voiceCreatePath) {
        return Response.json({ title: `Error ${status}`, status }, { status });
      }
      return undefined;
    });

    await user.click(await screen.findByRole('button', { name: 'Начать сцену' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(pattern);
    expect(screen.getByRole('button', { name: 'Повторить запуск' })).toBeVisible();
    expect(getUserMedia).not.toHaveBeenCalled();
    expect(FakeWebSocket.instances).toHaveLength(0);
  });

  it('explains missing AudioWorklet support without creating a scene', async () => {
    vi.stubGlobal('AudioWorkletNode', undefined);
    const user = openVoice(createHandler());

    await user.click(await screen.findByRole('button', { name: 'Начать сцену' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/AudioWorklet/);
    expect(callsTo('POST', voiceCreatePath)).toHaveLength(0);
    expect(FakeWebSocket.instances).toHaveLength(0);
  });

  it('explains a denied microphone and allows a retry', async () => {
    getUserMedia.mockRejectedValueOnce(new DOMException('Permission denied', 'NotAllowedError'));
    const user = openVoice(createHandler());

    await user.click(await screen.findByRole('button', { name: 'Начать сцену' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/микрофон/i);
    expect(screen.getByRole('button', { name: 'Повторить запуск' })).toBeVisible();
    expect(callsTo('POST', voiceCreatePath)).toHaveLength(1);
    expect(FakeWebSocket.instances).toHaveLength(0);
  });

  it('explains a WebSocket upgrade failure (1006) and allows a retry', async () => {
    FakeWebSocket.mode = 'fail';
    FakeWebSocket.failCode = 1006;
    const user = openVoice(createHandler());

    await user.click(await screen.findByRole('button', { name: 'Начать сцену' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/1006/);
    expect(screen.getByRole('button', { name: 'Повторить запуск' })).toBeVisible();
    expect(FakeWebSocket.instances).toHaveLength(1);
  });

  it('shows connection state, live subtitles and resets open subtitles on barge_in', async () => {
    const user = openVoice(createHandler());
    const socket = await startScene(user);

    expect(socket.url).toBe(`ws://${window.location.host}/ws/voice/${sessionId}`);
    expect(screen.getByRole('status')).toHaveTextContent('Подключение к сцене…');
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Сцена идёт'));

    const region = screen.getByRole('region', { name: 'Субтитры сцены' });
    socket.serverSend(
      JSON.stringify({ type: 'transcript_delta', role: 'PLAYER', text: 'При', final: false }),
    );
    expect(await within(region).findByText('При')).toBeVisible();
    socket.serverSend(
      JSON.stringify({ type: 'transcript_delta', role: 'PLAYER', text: 'вет', final: true }),
    );
    expect(await within(region).findByText('Привет')).toBeVisible();
    expect(within(region).getAllByRole('listitem')).toHaveLength(1);
    expect(within(region).getByText('Игрок')).toBeVisible();

    socket.serverSend(
      JSON.stringify({
        type: 'transcript_delta',
        role: 'DIRECTOR',
        text: 'Здравствуй.',
        final: true,
      }),
    );
    expect(await within(region).findByText('Здравствуй.')).toBeVisible();
    expect(within(region).getAllByRole('listitem')).toHaveLength(2);
    expect(within(region).getByText('Директор')).toBeVisible();

    socket.serverSend(
      JSON.stringify({ type: 'transcript_delta', role: 'PLAYER', text: 'Сто', final: false }),
    );
    expect(await within(region).findByText('Сто')).toBeVisible();
    socket.serverSend(JSON.stringify({ type: 'barge_in' }));
    await waitFor(() => {
      const line = within(region).getByText('Сто').closest('li');
      expect(line).toHaveAttribute('data-final', 'true');
    });
    const playback = FakeAudioWorkletNode.byName('voice-playback-processor');
    expect(
      playback.port.posted.some((entry) => {
        const data = entry.data as { type?: string } | null;
        return data?.type === 'clear';
      }),
    ).toBe(true);
  });

  it('switches mode only after server confirmation and toggles mute', async () => {
    const user = openVoice(createHandler());
    const socket = await startScene(user);
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Сцена идёт'));

    await user.click(screen.getByRole('button', { name: 'Пауза / Совет режиссёра' }));
    expect(sentPayloads(socket)).toContainEqual({ type: 'mode_switch', mode: 'COACH' });
    expect(screen.getByRole('button', { name: 'Пауза / Совет режиссёра' })).toBeVisible();
    socket.serverSend(JSON.stringify({ type: 'mode_switch', mode: 'COACH' }));
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'coach' }));
    expect(await screen.findByRole('button', { name: 'Вернуться в сцену' })).toBeEnabled();

    await user.click(screen.getByRole('button', { name: 'Вернуться в сцену' }));
    expect(sentPayloads(socket)).toContainEqual({ type: 'mode_switch', mode: 'ACTOR' });
    socket.serverSend(JSON.stringify({ type: 'mode_switch', mode: 'ACTOR' }));
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
    expect(await screen.findByRole('button', { name: 'Пауза / Совет режиссёра' })).toBeEnabled();

    const mute = screen.getByRole('button', { name: 'Выключить микрофон' });
    expect(mute).toHaveAttribute('aria-pressed', 'false');
    await user.click(mute);
    expect(screen.getByRole('button', { name: 'Включить микрофон' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(useAudioSessionStore.getState().isMicMuted).toBe(true);
    await user.click(screen.getByRole('button', { name: 'Включить микрофон' }));
    expect(screen.getByRole('button', { name: 'Выключить микрофон' })).toHaveAttribute(
      'aria-pressed',
      'false',
    );
  });

  it('sends end_scene, polls ANALYZING to COMPLETED and shows coach feedback', async () => {
    const active = makeSession();
    const analyzing: PrepSession = { ...active, status: 'ANALYZING' };
    const completed: PrepSession = {
      ...active,
      status: 'COMPLETED',
      coachFeedback: feedback,
      completedAt: '2026-01-01T00:10:00Z',
    };
    let pollCalls = 0;
    const user = openVoice(
      createHandler((url, method) => {
        if (method === 'GET' && url.pathname === sessionPath) {
          pollCalls += 1;
          return Response.json(pollCalls === 1 ? analyzing : completed);
        }
        return undefined;
      }),
    );
    const socket = await startScene(user);
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));

    await user.click(screen.getByRole('button', { name: 'Завершить сцену' }));
    expect(sentPayloads(socket)).toContainEqual({ type: 'end_scene' });
    expect(screen.getByRole('button', { name: 'Завершаем сцену…' })).toBeDisabled();
    socket.serverClose(1000, '');

    expect(await screen.findByText('Идёт разбор транскрипта…')).toBeVisible();
    const hits = await screen.findByRole(
      'region',
      { name: 'Подтверждённые черты' },
      { timeout: 5000 },
    );
    expect(within(hits).getByText('«Я не отдам тебе карту.»')).toBeVisible();
    expect(pollCalls).toBeGreaterThanOrEqual(2);
    expect(callsTo('POST', `${sessionPath}/analyze`)).toHaveLength(0);

    await user.click(screen.getByRole('button', { name: 'Начать новую сцену' }));
    expect(await screen.findByRole('button', { name: 'Начать сцену' })).toBeVisible();
  });

  it('offers a retry when the post-scene analysis FAILED', async () => {
    const failed: PrepSession = { ...makeSession(), status: 'FAILED' };
    const analyzing: PrepSession = { ...failed, status: 'ANALYZING' };
    let status: PrepSession['status'] = 'FAILED';
    const user = openVoice(
      createHandler((url, method) => {
        if (method === 'GET' && url.pathname === sessionPath) {
          return Response.json(status === 'FAILED' ? failed : analyzing);
        }
        if (method === 'POST' && url.pathname === `${sessionPath}/analyze`) {
          status = 'ANALYZING';
          return Response.json(analyzing, { status: 202 });
        }
        return undefined;
      }),
    );
    const socket = await startScene(user);
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
    await user.click(screen.getByRole('button', { name: 'Завершить сцену' }));
    socket.serverClose(1000, '');

    expect(
      await screen.findByText('Не удалось разобрать сцену. Попробуйте ещё раз.'),
    ).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Повторить разбор' }));
    await waitFor(() => expect(callsTo('POST', `${sessionPath}/analyze`)).toHaveLength(1));
    expect(await screen.findByText('Идёт разбор транскрипта…')).toBeVisible();
  });

  it.each(['ACTIVE', 'PAUSED'] as const)(
    'shows the empty transcript message when the session ends as %s',
    async (status) => {
      const ended: PrepSession = { ...makeSession(), status };
      const user = openVoice(
        createHandler((url, method) => {
          if (method === 'GET' && url.pathname === sessionPath) {
            return Response.json(ended);
          }
          return undefined;
        }),
      );
      const socket = await startScene(user);
      socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
      await user.click(screen.getByRole('button', { name: 'Завершить сцену' }));
      socket.serverClose(1000, '');

      expect(await screen.findByText(EMPTY_TRANSCRIPT_MESSAGE)).toBeVisible();
      expect(callsTo('POST', `${sessionPath}/analyze`)).toHaveLength(0);
      await user.click(screen.getByRole('button', { name: 'Начать новую сцену' }));
      expect(await screen.findByRole('button', { name: 'Начать сцену' })).toBeVisible();
    },
  );

  it('sends a best-effort end_scene on pagehide', async () => {
    const user = openVoice(createHandler());
    const socket = await startScene(user);
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));

    window.dispatchEvent(new Event('pagehide'));
    expect(sentPayloads(socket)).toContainEqual({ type: 'end_scene' });
    window.dispatchEvent(new Event('beforeunload'));
    expect(sentPayloads(socket).filter((payload) => payload.type === 'end_scene')).toHaveLength(1);
  });

  it('shows a connection error state and allows starting a new scene on abnormal close', async () => {
    const user = openVoice(createHandler());
    const socket = await startScene(user);
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Сцена идёт'));

    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'reconnecting' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Соединение восстанавливается…');
    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'error' }));
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Ошибка соединения'));

    socket.serverClose(1011, 'upstream failure');
    expect(await screen.findByRole('alert')).toBeVisible();
    const newScene = screen.getByRole('button', { name: 'Начать новую сцену' });
    await user.click(newScene);
    expect(await screen.findByRole('button', { name: 'Начать сцену' })).toBeVisible();
  });
});
