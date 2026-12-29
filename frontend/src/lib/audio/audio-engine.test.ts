import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import vm from 'node:vm';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  AUDIO_FRAME_MS,
  type AudioEngineConfig,
  AudioEngineError,
  AudioSessionEngine,
  type AudioSocketCloseInfo,
  CAPTURE_FRAME_BYTES,
  JITTER_BUFFER_FRAMES,
  JITTER_BUFFER_MAX_FRAMES,
  JITTER_BUFFER_MS,
  JitterBuffer,
  PLAYBACK_FRAME_BYTES,
  parseControlEvent,
  type VoiceControlEvent,
  type VoiceMode,
} from './audio-engine';
import { applySessionStatus, resetAudioSession, useAudioSessionStore } from './audio-session-store';

class FakeMessagePort {
  onmessage: ((event: { data: unknown }) => void) | null = null;
  posted: Array<{ data: unknown; transfer?: Transferable[] }> = [];

  postMessage(data: unknown, transfer?: Transferable[]): void {
    this.posted.push({ data, transfer });
  }

  emit(data: unknown): void {
    this.onmessage?.({ data });
  }

  audioFrames(): ArrayBuffer[] {
    return this.posted
      .map((entry) => entry.data)
      .filter((data): data is ArrayBuffer => data instanceof ArrayBuffer);
  }

  binaryCount(): number {
    return this.audioFrames().length;
  }
}

class FakeAudioWorkletNode {
  static instances: FakeAudioWorkletNode[] = [];

  readonly port = new FakeMessagePort();
  readonly connectedTo: unknown[] = [];
  disconnected = false;

  constructor(
    readonly context: unknown,
    readonly name: string,
    readonly options?: unknown,
  ) {
    FakeAudioWorkletNode.instances.push(this);
  }

  connect(destination: unknown): unknown {
    this.connectedTo.push(destination);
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
  readonly connectedTo: unknown[] = [];
  disconnected = false;

  constructor(readonly stream: unknown) {}

  connect(node: unknown): void {
    this.connectedTo.push(node);
  }

  disconnect(): void {
    this.disconnected = true;
  }
}

interface FakeGainNode {
  gain: { value: number };
  connectedTo: unknown[];
  disconnected: boolean;
  connect: (destination: unknown) => void;
  disconnect: () => void;
}

class FakeAudioContext {
  static instances: FakeAudioContext[] = [];

  readonly sampleRate = 48000;
  readonly destination = { name: 'destination' };
  readonly sources: FakeMediaStreamSource[] = [];
  readonly gains: FakeGainNode[] = [];
  readonly audioWorklet: { modules: string[]; addModule: (url: string) => Promise<void> };
  state: 'suspended' | 'running' | 'closed' = 'suspended';
  resumeCalls = 0;
  closeCalls = 0;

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
    this.resumeCalls += 1;
    this.state = 'running';
  }

  async close(): Promise<void> {
    this.closeCalls += 1;
    this.state = 'closed';
  }

  createMediaStreamSource(stream: unknown): FakeMediaStreamSource {
    const source = new FakeMediaStreamSource(stream);
    this.sources.push(source);
    return source;
  }

  createGain(): FakeGainNode {
    const gain: FakeGainNode = {
      gain: { value: 1 },
      connectedTo: [],
      disconnected: false,
      connect: (destination: unknown) => {
        gain.connectedTo.push(destination);
      },
      disconnect: () => {
        gain.disconnected = true;
      },
    };
    this.gains.push(gain);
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
  static readonly CLOSING = 2;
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

  sentBinary(): ArrayBuffer[] {
    return this.sent.filter((item): item is ArrayBuffer => item instanceof ArrayBuffer);
  }

  static reset(): void {
    FakeWebSocket.instances = [];
    FakeWebSocket.mode = 'open';
    FakeWebSocket.failCode = 1006;
  }
}

function playbackFrame(fill: number): ArrayBuffer {
  const bytes = new Uint8Array(PLAYBACK_FRAME_BYTES);
  bytes.fill(fill);
  return bytes.buffer;
}

function captureFrame(fill = 7): ArrayBuffer {
  const bytes = new Uint8Array(CAPTURE_FRAME_BYTES);
  bytes.fill(fill);
  return bytes.buffer;
}

let getUserMedia: ReturnType<typeof vi.fn>;

beforeEach(() => {
  vi.useFakeTimers();
  FakeWebSocket.reset();
  FakeAudioWorkletNode.reset();
  FakeAudioContext.reset();
  useAudioSessionStore.getState().reset();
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
  vi.useRealTimers();
  vi.unstubAllGlobals();
  resetAudioSession();
});

interface ConnectedEngine {
  engine: AudioSessionEngine;
  config: AudioEngineConfig;
  socket: FakeWebSocket;
  capture: FakeAudioWorkletNode;
  playback: FakeAudioWorkletNode;
  events: VoiceControlEvent[];
  closeEvents: AudioSocketCloseInfo[];
  context: FakeAudioContext;
}

async function connectEngine(overrides?: Partial<AudioEngineConfig>): Promise<ConnectedEngine> {
  const events: VoiceControlEvent[] = [];
  const closeEvents: AudioSocketCloseInfo[] = [];
  const engine = new AudioSessionEngine();
  const config: AudioEngineConfig = {
    wsUrl: 'ws://localhost/ws/voice/session-1',
    onControlEvent: (event) => events.push(event),
    onSocketClose: (info) => closeEvents.push(info),
    ...overrides,
  };
  await engine.connect(config);
  const socket = FakeWebSocket.instances.at(-1);
  const context = FakeAudioContext.instances.at(-1);
  if (!socket || !context) {
    throw new Error('Engine did not create WebSocket/AudioContext');
  }
  return {
    engine,
    config,
    socket,
    context,
    capture: FakeAudioWorkletNode.byName('voice-capture-processor'),
    playback: FakeAudioWorkletNode.byName('voice-playback-processor'),
    events,
    closeEvents,
  };
}

describe('AudioSessionEngine.connect', () => {
  it('wires AudioWorklet capture/playback, microphone constraints and the WebSocket', async () => {
    const { engine, socket, capture, playback, context, config } = await connectEngine();

    expect(socket.url).toBe(config.wsUrl);
    expect(socket.binaryType).toBe('arraybuffer');
    expect(engine.isConnected).toBe(true);
    expect(context.audioWorklet.modules).toHaveLength(1);
    expect(String(context.audioWorklet.modules[0])).toContain('voice-worklet-processor');

    expect(getUserMedia).toHaveBeenCalledTimes(1);
    expect(getUserMedia).toHaveBeenCalledWith({
      audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
      video: false,
    });

    expect(context.sources).toHaveLength(1);
    expect(context.sources[0]?.connectedTo).toContain(capture);
    expect(capture.options).toMatchObject({ numberOfInputs: 1, numberOfOutputs: 1 });
    expect(typeof capture.port.onmessage).toBe('function');
    // Capture is pulled through a muted gain so the microphone is never played back.
    const captureSink = context.gains[0];
    expect(captureSink?.gain.value).toBe(0);
    expect(capture.connectedTo).toContain(captureSink);
    expect(captureSink?.connectedTo).toContain(context.destination);

    expect(playback.options).toMatchObject({ numberOfInputs: 0, numberOfOutputs: 1 });
    expect(playback.connectedTo).toContain(context.destination);
    expect(playback.port.audioFrames()).toHaveLength(0);

    // Connection starts in "connecting" until the server sends session_status.
    expect(useAudioSessionStore.getState().connectionState).toBe('connecting');
  });

  it('rejects when AudioWorklet is not available and does not create a WebSocket', async () => {
    vi.stubGlobal('AudioWorkletNode', undefined);
    const engine = new AudioSessionEngine();

    await expect(
      engine.connect({ wsUrl: 'ws://localhost/ws/voice/1', onControlEvent: vi.fn() }),
    ).rejects.toMatchObject({ name: 'AudioEngineError', code: 'unsupported' });
    expect(FakeWebSocket.instances).toHaveLength(0);
    expect(engine.isConnected).toBe(false);
    expect(useAudioSessionStore.getState().connectionState).toBe('error');
  });

  it('rejects with a microphone error when getUserMedia is denied and cleans up the context', async () => {
    getUserMedia.mockRejectedValueOnce(new DOMException('Permission denied', 'NotAllowedError'));
    const engine = new AudioSessionEngine();

    const error = await engine
      .connect({ wsUrl: 'ws://localhost/ws/voice/1', onControlEvent: vi.fn() })
      .catch((reason: unknown) => reason);

    expect(error).toBeInstanceOf(AudioEngineError);
    expect((error as AudioEngineError).code).toBe('microphone');
    expect(FakeWebSocket.instances).toHaveLength(0);
    expect(FakeAudioContext.instances[0]?.closeCalls).toBe(1);
    expect(engine.isConnected).toBe(false);
    expect(useAudioSessionStore.getState().connectionState).toBe('error');
  });

  it('rejects with a websocket error on upgrade failure (close 1006) and releases audio resources', async () => {
    FakeWebSocket.mode = 'fail';
    const streamHolder: FakeStream = createFakeStream();
    getUserMedia.mockResolvedValueOnce(streamHolder);
    const engine = new AudioSessionEngine();

    const error = await engine
      .connect({ wsUrl: 'ws://localhost/ws/voice/1', onControlEvent: vi.fn() })
      .catch((reason: unknown) => reason);

    expect(error).toBeInstanceOf(AudioEngineError);
    expect((error as AudioEngineError).code).toBe('websocket');
    expect((error as AudioEngineError).wsCloseCode).toBe(1006);
    expect(streamHolder.getTracks()[0]?.stop).toHaveBeenCalled();
    expect(FakeAudioContext.instances[0]?.closeCalls).toBe(1);
    expect(FakeAudioWorkletNode.instances.every((node) => node.disconnected)).toBe(true);
    expect(engine.isConnected).toBe(false);
    expect(useAudioSessionStore.getState().connectionState).toBe('error');
  });

  it('never uses ScriptProcessorNode in the audio implementation', () => {
    const sourceFiles = ['audio-engine.ts', 'voice-worklet-processor.js'];
    for (const file of sourceFiles) {
      const content = readFileSync(resolve(process.cwd(), 'src/lib/audio', file), 'utf8');
      expect(content).not.toMatch(/ScriptProcessor/);
    }
  });
});

describe('AudioSessionEngine binary audio', () => {
  it('sends captured 640-byte PCM16 frames from the capture worklet as binary WebSocket frames', async () => {
    const { engine, socket, capture } = await connectEngine();
    const frame = captureFrame(1);

    capture.port.emit(frame);

    expect(socket.sentBinary()).toEqual([frame]);
    expect(engine.isConnected).toBe(true);

    // Non-binary messages from the worklet are ignored.
    capture.port.emit('not-a-frame');
    expect(socket.sent).toHaveLength(1);
  });

  it('buffers 80 ms (4 frames) of playback before a smooth start and keeps frame order', async () => {
    const { engine, socket, playback } = await connectEngine();
    expect(JITTER_BUFFER_MS).toBe(80);
    expect(JITTER_BUFFER_FRAMES).toBe(4);

    for (let i = 1; i <= 3; i += 1) {
      socket.serverSend(playbackFrame(i));
    }
    vi.advanceTimersByTime(AUDIO_FRAME_MS * 3);
    expect(playback.port.binaryCount()).toBe(0);
    expect(engine.isPlaying).toBe(false);
    expect(engine.bufferedPlaybackFrames).toBe(3);
    expect(engine.bufferedPlaybackMs).toBe(60);

    socket.serverSend(playbackFrame(4));
    expect(engine.bufferedPlaybackMs).toBe(80);

    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(playback.port.binaryCount()).toBe(1);
    expect(engine.isPlaying).toBe(true);
    expect(new Uint8Array(playback.port.audioFrames()[0] as ArrayBuffer)[0]).toBe(1);

    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(playback.port.binaryCount()).toBe(4);
    expect(playback.port.audioFrames().map((frame) => new Uint8Array(frame)[0])).toEqual([
      1, 2, 3, 4,
    ]);

    // Underrun: playback stops and needs a fresh 80 ms cushion before resuming.
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(engine.isPlaying).toBe(false);
    socket.serverSend(playbackFrame(5));
    socket.serverSend(playbackFrame(6));
    vi.advanceTimersByTime(AUDIO_FRAME_MS * 4);
    expect(playback.port.binaryCount()).toBe(4);
    socket.serverSend(playbackFrame(7));
    socket.serverSend(playbackFrame(8));
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(playback.port.binaryCount()).toBe(5);
    expect(new Uint8Array(playback.port.audioFrames()[4] as ArrayBuffer)[0]).toBe(5);
  });

  it('splits larger binary downstream messages into 960-byte playback frames and ignores invalid buffers', async () => {
    const { engine, socket, playback } = await connectEngine();
    const combined = new Uint8Array(PLAYBACK_FRAME_BYTES * 3);
    for (let i = 0; i < combined.length; i += 1) {
      combined[i] = i < PLAYBACK_FRAME_BYTES ? 1 : i < PLAYBACK_FRAME_BYTES * 2 ? 2 : 3;
    }

    socket.serverSend(combined.buffer);
    expect(engine.bufferedPlaybackFrames).toBe(3);
    expect(engine.bufferedPlaybackMs).toBe(60);

    // A partial frame is kept until the rest arrives (2 x 480-byte chunks = 1 frame).
    socket.serverSend(new Uint8Array(480).fill(4).buffer);
    expect(engine.bufferedPlaybackFrames).toBe(3);
    socket.serverSend(new Uint8Array(480).fill(4).buffer);
    expect(engine.bufferedPlaybackFrames).toBe(4);
    expect(engine.bufferedPlaybackMs).toBe(80);

    vi.advanceTimersByTime(AUDIO_FRAME_MS * 4);
    expect(playback.port.binaryCount()).toBe(4);
    expect(new Uint8Array(playback.port.audioFrames()[3] as ArrayBuffer)[0]).toBe(4);

    // Empty and malformed binary frames do not crash or enqueue anything.
    socket.serverSend(new ArrayBuffer(0));
    socket.serverSend(new ArrayBuffer(3));
    expect(engine.bufferedPlaybackFrames).toBe(0);
  });

  it('caps the playback buffer and drops the oldest frames on overflow', async () => {
    const { engine, socket } = await connectEngine();
    for (let i = 0; i < JITTER_BUFFER_MAX_FRAMES + 10; i += 1) {
      socket.serverSend(playbackFrame(i % 250));
    }
    expect(engine.bufferedPlaybackFrames).toBe(JITTER_BUFFER_MAX_FRAMES);
  });
});

describe('AudioSessionEngine barge-in', () => {
  it('clears the playback buffer and silences the playback worklet immediately on server barge_in', async () => {
    const { engine, socket, playback, events } = await connectEngine();
    for (let i = 1; i <= 8; i += 1) {
      socket.serverSend(playbackFrame(i));
    }
    vi.advanceTimersByTime(AUDIO_FRAME_MS * 2);
    expect(playback.port.binaryCount()).toBe(2);
    expect(engine.isPlaying).toBe(true);

    socket.serverSend(JSON.stringify({ type: 'barge_in' }));

    expect(engine.isPlaying).toBe(false);
    expect(engine.bufferedPlaybackFrames).toBe(0);
    expect(engine.bufferedPlaybackMs).toBe(0);
    expect(playback.port.posted.at(-1)?.data).toEqual({ type: 'clear' });
    expect(events.at(-1)).toEqual({ type: 'barge_in' });

    // No buffered audio is played on subsequent ticks.
    vi.advanceTimersByTime(AUDIO_FRAME_MS * 6);
    expect(playback.port.binaryCount()).toBe(2);

    // Playback resumes with a fresh 80 ms cushion and new frames only.
    for (let i = 1; i <= 4; i += 1) {
      socket.serverSend(playbackFrame(100 + i));
    }
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(playback.port.binaryCount()).toBe(3);
    expect(new Uint8Array(playback.port.audioFrames()[2] as ArrayBuffer)[0]).toBe(101);
  });

  it('clears playback immediately via the bargeIn() method and is a safe no-op when idle', async () => {
    const idleEngine = new AudioSessionEngine();
    expect(() => idleEngine.bargeIn()).not.toThrow();

    const { engine, socket, playback } = await connectEngine();
    for (let i = 1; i <= 6; i += 1) {
      socket.serverSend(playbackFrame(i));
    }
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(playback.port.binaryCount()).toBe(1);

    engine.bargeIn();

    expect(engine.bufferedPlaybackFrames).toBe(0);
    expect(engine.isPlaying).toBe(false);
    expect(playback.port.posted.at(-1)?.data).toEqual({ type: 'clear' });
    vi.advanceTimersByTime(AUDIO_FRAME_MS * 4);
    expect(playback.port.binaryCount()).toBe(1);
  });
});

describe('AudioSessionEngine mute', () => {
  it('stops sending microphone audio while muted without affecting incoming playback', async () => {
    const { engine, socket, capture, playback } = await connectEngine();

    engine.setMuted(true);
    expect(engine.isMuted).toBe(true);
    expect(useAudioSessionStore.getState().isMicMuted).toBe(true);

    for (let i = 1; i <= 4; i += 1) {
      capture.port.emit(captureFrame(i));
    }
    expect(socket.sentBinary()).toHaveLength(0);

    socket.serverSend(playbackFrame(1));
    socket.serverSend(playbackFrame(2));
    socket.serverSend(playbackFrame(3));
    socket.serverSend(playbackFrame(4));
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(playback.port.binaryCount()).toBe(1);

    engine.setMuted(false);
    expect(useAudioSessionStore.getState().isMicMuted).toBe(false);
    const frame = captureFrame(9);
    capture.port.emit(frame);
    expect(socket.sentBinary()).toEqual([frame]);
  });
});

describe('AudioSessionEngine control protocol', () => {
  it('sends mode_switch and end_scene as camelCase JSON text frames', async () => {
    const { engine, socket } = await connectEngine();

    engine.sendModeSwitch('COACH');
    engine.sendModeSwitch('ACTOR');
    engine.sendModeSwitch('INVALID' as VoiceMode);
    engine.sendEndScene();
    engine.sendEndScene();

    expect(socket.sentText()).toEqual([
      JSON.stringify({ type: 'mode_switch', mode: 'COACH' }),
      JSON.stringify({ type: 'mode_switch', mode: 'ACTOR' }),
      JSON.stringify({ type: 'end_scene' }),
    ]);
    expect(
      socket.sentText().every((item) => !item.includes('mode_switch') || item.includes('"mode"')),
    ).toBe(true);
  });

  it('forwards valid server events and maps session_status into the store', async () => {
    const { socket, events } = await connectEngine();

    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'connecting' }));
    expect(useAudioSessionStore.getState().connectionState).toBe('connecting');

    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
    expect(useAudioSessionStore.getState().connectionState).toBe('live');
    expect(useAudioSessionStore.getState().isCoachPaused).toBe(false);

    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'coach' }));
    expect(useAudioSessionStore.getState().connectionState).toBe('live');
    expect(useAudioSessionStore.getState().isCoachPaused).toBe(true);

    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'reconnecting' }));
    expect(useAudioSessionStore.getState().connectionState).toBe('reconnecting');

    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'error' }));
    expect(useAudioSessionStore.getState().connectionState).toBe('error');

    socket.serverSend(
      JSON.stringify({
        type: 'transcript_delta',
        role: 'DIRECTOR',
        text: 'Маяк мигает.',
        final: false,
      }),
    );
    socket.serverSend(
      JSON.stringify({
        type: 'transcript_delta',
        role: 'PLAYER',
        text: 'Я подхожу ближе.',
        final: true,
      }),
    );
    socket.serverSend(JSON.stringify({ type: 'mode_switch', mode: 'COACH' }));

    expect(events).toContainEqual({ type: 'session_status', state: 'coach' });
    expect(events).toContainEqual({
      type: 'transcript_delta',
      role: 'DIRECTOR',
      text: 'Маяк мигает.',
      final: false,
    });
    expect(events).toContainEqual({
      type: 'transcript_delta',
      role: 'PLAYER',
      text: 'Я подхожу ближе.',
      final: true,
    });
    expect(events.at(-1)).toEqual({ type: 'mode_switch', mode: 'COACH' });
  });

  it('ignores unknown, malformed and mistyped events without crashing and keeps working', async () => {
    const { socket, events, engine } = await connectEngine();

    const garbage: unknown[] = [
      'not json at all',
      'null',
      '[]',
      '42',
      '"session_status"',
      JSON.stringify({ type: 'unknown_event', payload: { ok: true } }),
      JSON.stringify({ type: 'session_status', state: 'paused' }),
      JSON.stringify({ type: 'session_status' }),
      JSON.stringify({ type: 'transcript_delta', role: 'NARRATOR', text: 'x', final: false }),
      JSON.stringify({ type: 'transcript_delta', role: 'PLAYER', text: 'x', final: 'yes' }),
      JSON.stringify({ type: 'transcript_delta', role: 'PLAYER', text: 42, final: true }),
      JSON.stringify({ type: 'mode_switch', mode: 'DIRECTOR' }),
      JSON.stringify({ type: 'mode_switch' }),
      JSON.stringify({ type: 42 }),
      new ArrayBuffer(2),
      new ArrayBuffer(0),
      null,
      undefined,
    ];
    for (const item of garbage) {
      expect(() => socket.serverSend(item)).not.toThrow();
    }

    expect(events).toHaveLength(0);
    expect(engine.isConnected).toBe(true);

    socket.serverSend(JSON.stringify({ type: 'session_status', state: 'live' }));
    socket.serverSend(JSON.stringify({ type: 'barge_in' }));
    expect(events).toEqual([{ type: 'session_status', state: 'live' }, { type: 'barge_in' }]);
  });

  it('parseControlEvent validates the wire contract', () => {
    expect(parseControlEvent('{"type":"barge_in"}')).toEqual({ type: 'barge_in' });
    expect(parseControlEvent('{"type":"mode_switch","mode":"COACH"}')).toEqual({
      type: 'mode_switch',
      mode: 'COACH',
    });
    expect(parseControlEvent('{"type":"session_status","state":"coach"}')).toEqual({
      type: 'session_status',
      state: 'coach',
    });
    expect(
      parseControlEvent('{"type":"transcript_delta","role":"PLAYER","text":"Привет","final":true}'),
    ).toEqual({ type: 'transcript_delta', role: 'PLAYER', text: 'Привет', final: true });
    expect(parseControlEvent('{broken')).toBeNull();
    expect(parseControlEvent('{"type":"session_status","state":"idle"}')).toBeNull();
    expect(parseControlEvent('{"type":"transcript_delta","role":"PLAYER","text":"x"}')).toBeNull();
    expect(parseControlEvent('{"type":"future"}')).toBeNull();
  });
});

describe('AudioSessionEngine disconnect and socket lifecycle', () => {
  it('cleanly closes audio nodes, microphone track and WebSocket and is safe to call repeatedly', async () => {
    const streamHolder = createFakeStream();
    getUserMedia.mockResolvedValueOnce(streamHolder);
    const { engine, socket, capture, playback, context } = await connectEngine();
    const track = streamHolder.getTracks()[0];

    socket.serverSend(playbackFrame(1));
    socket.serverSend(playbackFrame(2));
    socket.serverSend(playbackFrame(3));
    socket.serverSend(playbackFrame(4));
    const sentBeforeDisconnect = socket.sent.length;

    await engine.disconnect();

    expect(socket.closedWith?.code).toBe(1000);
    expect(socket.readyState).toBe(FakeWebSocket.CLOSED);
    expect(socket.onmessage).toBeNull();
    expect(socket.onclose).toBeNull();
    expect(capture.disconnected).toBe(true);
    expect(capture.port.onmessage).toBeNull();
    expect(context.gains[0]?.disconnected).toBe(true);
    expect(playback.disconnected).toBe(true);
    expect(context.sources[0]?.disconnected).toBe(true);
    expect(track?.stop).toHaveBeenCalledTimes(1);
    expect(context.closeCalls).toBe(1);
    expect(engine.isConnected).toBe(false);
    expect(engine.bufferedPlaybackFrames).toBe(0);
    expect(engine.isPlaying).toBe(false);
    expect(useAudioSessionStore.getState()).toMatchObject({
      connectionState: 'idle',
      isMicMuted: false,
      isCoachPaused: false,
    });

    // Timers are stopped: no playback pumping after disconnect.
    vi.advanceTimersByTime(AUDIO_FRAME_MS * 10);
    expect(playback.port.binaryCount()).toBe(0);

    // Sending after disconnect is a no-op and never touches the closed socket.
    engine.sendModeSwitch('COACH');
    engine.sendEndScene();
    engine.setMuted(true);
    engine.bargeIn();
    expect(socket.sent).toHaveLength(sentBeforeDisconnect);

    // Repeated disconnect is safe.
    await expect(engine.disconnect()).resolves.toBeUndefined();
    await expect(engine.disconnect()).resolves.toBeUndefined();
    expect(track?.stop).toHaveBeenCalledTimes(1);
  });

  it('handles a server close (1000 after end_scene): notifies onSocketClose and releases resources', async () => {
    const streamHolder = createFakeStream();
    getUserMedia.mockResolvedValueOnce(streamHolder);
    const { engine, socket, capture, playback, context, closeEvents } = await connectEngine();
    const track = streamHolder.getTracks()[0];

    socket.serverSend(playbackFrame(1));
    socket.serverSend(playbackFrame(2));
    socket.serverSend(playbackFrame(3));
    socket.serverSend(playbackFrame(4));
    vi.advanceTimersByTime(AUDIO_FRAME_MS);
    expect(playback.port.binaryCount()).toBe(1);

    socket.serverClose(1000, 'scene ended');

    expect(closeEvents).toEqual([{ code: 1000, reason: 'scene ended', wasClean: true }]);
    expect(engine.isConnected).toBe(false);
    expect(engine.bufferedPlaybackFrames).toBe(0);
    expect(capture.disconnected).toBe(true);
    expect(playback.disconnected).toBe(true);
    expect(track?.stop).toHaveBeenCalled();
    expect(context.closeCalls).toBe(1);
    expect(useAudioSessionStore.getState().connectionState).toBe('idle');

    vi.advanceTimersByTime(AUDIO_FRAME_MS * 5);
    expect(playback.port.binaryCount()).toBe(1);

    // A later disconnect is still safe and does not re-close the socket.
    await engine.disconnect();
    expect(socket.closedWith).toBeNull();
    expect(closeEvents).toHaveLength(1);
  });

  it('reports abnormal server close codes as an error state through onSocketClose', async () => {
    const { socket, closeEvents } = await connectEngine();
    socket.serverSend('{"type":"session_status","state":"live"}');

    socket.serverClose(1011, 'upstream failed');

    expect(closeEvents).toEqual([{ code: 1011, reason: 'upstream failed', wasClean: false }]);
    expect(useAudioSessionStore.getState().connectionState).toBe('error');
  });

  it('supports reconnecting after disconnect with a fresh audio graph and socket', async () => {
    const first = await connectEngine();
    await first.engine.disconnect();

    await first.engine.connect(first.config);

    expect(FakeAudioContext.instances).toHaveLength(2);
    expect(FakeWebSocket.instances).toHaveLength(2);
    expect(first.engine.isConnected).toBe(true);
    expect(useAudioSessionStore.getState().connectionState).toBe('connecting');

    const socket = FakeWebSocket.instances[1] as FakeWebSocket;
    socket.serverSend('{"type":"session_status","state":"live"}');
    expect(useAudioSessionStore.getState().connectionState).toBe('live');
    await first.engine.disconnect();
  });

  it('connect() while connected replaces the previous connection', async () => {
    const first = await connectEngine();
    const oldSocket = first.socket;

    await first.engine.connect({ ...first.config, wsUrl: 'ws://localhost/ws/voice/session-2' });

    expect(oldSocket.readyState).toBe(FakeWebSocket.CLOSED);
    expect(FakeWebSocket.instances).toHaveLength(2);
    expect(FakeWebSocket.instances[1]?.url).toBe('ws://localhost/ws/voice/session-2');
    expect(first.engine.isConnected).toBe(true);
    await first.engine.disconnect();
  });
});

describe('JitterBuffer', () => {
  it('releases frames only after 80 ms are buffered and resets on clear', () => {
    const buffer = new JitterBuffer();
    expect(buffer.size).toBe(0);
    expect(buffer.isPlaying).toBe(false);
    expect(buffer.pull()).toBeNull();

    buffer.push(playbackFrame(1));
    buffer.push(playbackFrame(2));
    buffer.push(playbackFrame(3));
    expect(buffer.bufferedMs).toBe(60);
    expect(buffer.pull()).toBeNull();

    buffer.push(playbackFrame(4));
    expect(buffer.bufferedMs).toBe(80);
    const first = buffer.pull();
    expect(first).toBeInstanceOf(ArrayBuffer);
    expect(buffer.isPlaying).toBe(true);
    expect(buffer.size).toBe(3);

    buffer.push(playbackFrame(5));
    buffer.clear();
    expect(buffer.size).toBe(0);
    expect(buffer.isPlaying).toBe(false);
    expect(buffer.pull()).toBeNull();
    expect(JITTER_BUFFER_FRAMES).toBe(4);
  });

  it('stops at an underrun and re-buffers 80 ms before resuming', () => {
    const buffer = new JitterBuffer();
    for (let i = 0; i < 4; i += 1) {
      buffer.push(playbackFrame(i));
    }
    expect(buffer.pull()).not.toBeNull();
    expect(buffer.pull()).not.toBeNull();
    expect(buffer.pull()).not.toBeNull();
    expect(buffer.pull()).not.toBeNull();
    expect(buffer.isPlaying).toBe(false);
    expect(buffer.pull()).toBeNull();
    buffer.push(playbackFrame(9));
    expect(buffer.pull()).toBeNull();
    expect(buffer.isPlaying).toBe(false);
  });
});

describe('voice-worklet-processor', () => {
  class FakePort {
    readonly messages: unknown[] = [];
    onmessage: ((event: { data: unknown }) => void) | null = null;

    postMessage(data: unknown): void {
      this.messages.push(data);
    }
  }

  class FakeAudioWorkletProcessor {
    readonly port = new FakePort();

    process(_inputs: Float32Array[][], _outputs?: Float32Array[][]): boolean {
      return true;
    }
  }

  interface WorkletProcessorLike {
    port: FakePort;
    process: (inputs: Float32Array[][], outputs?: Float32Array[][]) => boolean;
  }

  function loadWorklet(sampleRate: number): Map<string, new () => WorkletProcessorLike> {
    const code = readFileSync(
      resolve(process.cwd(), 'src/lib/audio/voice-worklet-processor.js'),
      'utf8',
    );
    const registry = new Map<string, new () => WorkletProcessorLike>();
    const sandbox = {
      AudioWorkletProcessor: FakeAudioWorkletProcessor,
      registerProcessor: (name: string, processor: new () => WorkletProcessorLike) => {
        registry.set(name, processor);
      },
      sampleRate,
      ArrayBuffer,
      Float32Array,
      Int16Array,
      Math,
    };
    vm.runInNewContext(code, sandbox);
    return registry;
  }

  it('registers the capture and playback processors', () => {
    const registry = loadWorklet(48000);
    expect([...registry.keys()].sort()).toEqual([
      'voice-capture-processor',
      'voice-playback-processor',
    ]);
  });

  it('captures mono audio into 640-byte PCM16 LE frames every 20 ms at 48 kHz context', () => {
    const registry = loadWorklet(48000);
    const Capture = registry.get('voice-capture-processor');
    if (!Capture) {
      throw new Error('capture processor missing');
    }
    const processor = new Capture();
    const block = new Float32Array(128).fill(0.5);

    // 960 input samples at 48 kHz = 20 ms = 320 output samples at 16 kHz; 8 blocks = 1024 samples.
    for (let i = 0; i < 8; i += 1) {
      expect(processor.process([[block]])).toBe(true);
    }

    const messages = processor.port.messages;
    expect(messages).toHaveLength(1);
    const frame = messages[0] as ArrayBuffer;
    expect(frame.byteLength).toBe(CAPTURE_FRAME_BYTES);
    const samples = new Int16Array(frame);
    expect(samples).toHaveLength(320);
    expect(samples[0]).toBeGreaterThan(16000);
    expect(samples[319]).toBeGreaterThan(16000);
  });

  it('plays 960-byte PCM16 frames resampled to the context rate and clears on barge-in', () => {
    const registry = loadWorklet(48000);
    const Playback = registry.get('voice-playback-processor');
    if (!Playback) {
      throw new Error('playback processor missing');
    }
    const processor = new Playback();
    const frame = new Int16Array(480);
    frame.fill(16384);
    processor.port.onmessage?.({ data: frame.buffer });

    const output = new Float32Array(128);
    processor.process([], [[output]]);
    expect(output[0]).toBeCloseTo(0.5, 2);
    expect(output[127]).toBeCloseTo(0.5, 2);

    processor.port.onmessage?.({ data: { type: 'clear' } });
    const silent = new Float32Array(128).fill(1);
    processor.process([], [[silent]]);
    expect(silent[0]).toBe(0);
    expect(silent[127]).toBe(0);
  });

  it('applies session status helper exported by the store (sanity)', () => {
    applySessionStatus('coach');
    expect(useAudioSessionStore.getState().isCoachPaused).toBe(true);
    expect(useAudioSessionStore.getState().connectionState).toBe('live');
  });
});
