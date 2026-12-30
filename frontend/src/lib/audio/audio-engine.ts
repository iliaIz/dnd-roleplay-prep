import {
  applySessionStatus,
  resetAudioSession,
  useAudioSessionStore,
  type VoiceSessionStatusState,
} from './audio-session-store';
import workletModuleUrl from './voice-worklet-processor.js?url&no-inline';

/** Upstream capture: PCM16 LE mono, 16 kHz, 20 ms frames (320 samples = 640 bytes). */
export const CAPTURE_SAMPLE_RATE = 16_000;
export const CAPTURE_FRAME_SAMPLES = 320;
export const CAPTURE_FRAME_BYTES = 640;

/** Downstream playback: PCM16 LE mono, 24 kHz, 20 ms frames (480 samples = 960 bytes). */
export const PLAYBACK_SAMPLE_RATE = 24_000;
export const PLAYBACK_FRAME_SAMPLES = 480;
export const PLAYBACK_FRAME_BYTES = 960;

export const AUDIO_FRAME_MS = 20;

/** Playback jitter buffer: 4 frames x 20 ms = 80 ms before smooth start. */
export const JITTER_BUFFER_FRAMES = 4;
export const JITTER_BUFFER_MS = JITTER_BUFFER_FRAMES * AUDIO_FRAME_MS;
/** Upper bound for the playback queue (1 s); oldest frames are dropped beyond it. */
export const JITTER_BUFFER_MAX_FRAMES = 50;

const CAPTURE_PROCESSOR_NAME = 'voice-capture-processor';
const PLAYBACK_PROCESSOR_NAME = 'voice-playback-processor';
const WS_READY_STATE_OPEN = 1;

export type VoiceMode = 'ACTOR' | 'COACH';
export type TranscriptRole = 'PLAYER' | 'DIRECTOR';

export interface SessionStatusEvent {
  type: 'session_status';
  state: VoiceSessionStatusState;
}

export interface TranscriptDeltaEvent {
  type: 'transcript_delta';
  role: TranscriptRole;
  text: string;
  final: boolean;
}

export interface BargeInEvent {
  type: 'barge_in';
}

export interface ModeSwitchEvent {
  type: 'mode_switch';
  mode: VoiceMode;
}

/** Known server -> client control events (unknown/malformed frames are ignored). */
export type VoiceControlEvent =
  | SessionStatusEvent
  | TranscriptDeltaEvent
  | BargeInEvent
  | ModeSwitchEvent;

export interface AudioSocketCloseInfo {
  code: number;
  reason: string;
  wasClean: boolean;
}

export interface AudioEngineConfig {
  wsUrl: string;
  onControlEvent: (event: VoiceControlEvent) => void;
  /**
   * Optional: called when the WebSocket closes after a successful connect
   * (for example code 1000 after `end_scene`, or 1006/1011 on failure).
   */
  onSocketClose?: (info: AudioSocketCloseInfo) => void;
}

export type AudioEngineErrorCode =
  | 'unsupported'
  | 'microphone'
  | 'worklet'
  | 'websocket'
  | 'connection';

/** Typed failure raised by `AudioSessionEngine.connect()`. */
export class AudioEngineError extends Error {
  readonly code: AudioEngineErrorCode;
  readonly wsCloseCode?: number;

  constructor(
    code: AudioEngineErrorCode,
    message: string,
    options?: { cause?: unknown; wsCloseCode?: number },
  ) {
    super(message, options?.cause === undefined ? undefined : { cause: options.cause });
    this.name = 'AudioEngineError';
    this.code = code;
    this.wsCloseCode = options?.wsCloseCode;
  }
}

const SESSION_STATUS_STATES: readonly VoiceSessionStatusState[] = [
  'connecting',
  'live',
  'coach',
  'reconnecting',
  'error',
];
const VOICE_MODES: readonly VoiceMode[] = ['ACTOR', 'COACH'];
const TRANSCRIPT_ROLES: readonly TranscriptRole[] = ['PLAYER', 'DIRECTOR'];

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isOneOf<T extends string>(value: unknown, allowed: readonly T[]): value is T {
  return typeof value === 'string' && (allowed as readonly string[]).includes(value);
}

/**
 * Parses and validates one text control frame. Returns `null` for invalid JSON or
 * unknown/malformed events so the engine can ignore them without crashing.
 */
export function parseControlEvent(raw: string): VoiceControlEvent | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return null;
  }
  return parseControlEventObject(parsed);
}

/** Validates an already-parsed control event object. */
export function parseControlEventObject(value: unknown): VoiceControlEvent | null {
  if (!isRecord(value) || typeof value.type !== 'string') {
    return null;
  }
  switch (value.type) {
    case 'session_status':
      return isOneOf(value.state, SESSION_STATUS_STATES)
        ? { type: 'session_status', state: value.state }
        : null;
    case 'transcript_delta':
      if (
        !isOneOf(value.role, TRANSCRIPT_ROLES) ||
        typeof value.text !== 'string' ||
        typeof value.final !== 'boolean'
      ) {
        return null;
      }
      return { type: 'transcript_delta', role: value.role, text: value.text, final: value.final };
    case 'barge_in':
      return { type: 'barge_in' };
    case 'mode_switch':
      return isOneOf(value.mode, VOICE_MODES) ? { type: 'mode_switch', mode: value.mode } : null;
    default:
      return null;
  }
}

/**
 * Playback jitter gate. Holds 20 ms PCM16 frames until 4 frames (80 ms) are buffered,
 * then opens the gate and releases all of them at once; while the gate is open every new
 * whole frame is released immediately. The gate closes again when the playback worklet
 * reports that its queue drained (`markDrained()`) or on `clear()` (barge-in/teardown).
 */
export class JitterBuffer {
  private frames: ArrayBuffer[] = [];
  private playing = false;

  get size(): number {
    return this.frames.length;
  }

  get bufferedMs(): number {
    return this.frames.length * AUDIO_FRAME_MS;
  }

  get isPlaying(): boolean {
    return this.playing;
  }

  push(frame: ArrayBuffer): void {
    this.frames.push(frame);
    if (this.frames.length > JITTER_BUFFER_MAX_FRAMES) {
      this.frames.shift();
    }
  }

  /**
   * Removes and returns the frames that should be posted to the playback worklet now.
   * Returns an empty list while the gate is closed and fewer than 4 frames are buffered.
   */
  takeReadyFrames(): ArrayBuffer[] {
    if (!this.playing) {
      if (this.frames.length < JITTER_BUFFER_FRAMES) {
        return [];
      }
      this.playing = true;
    }
    const ready = this.frames;
    this.frames = [];
    return ready;
  }

  /** Closes the gate after the worklet reports that playback drained. */
  markDrained(): void {
    this.playing = false;
  }

  clear(): void {
    this.frames = [];
    this.playing = false;
  }
}

interface PendingSocketOpen {
  socket: WebSocket;
  resolve: () => void;
  reject: (error: AudioEngineError) => void;
}

/**
 * React-independent voice scene engine: microphone capture and playback through
 * `AudioWorkletNode` only, binary PCM16 frames over WebSocket, JSON control events,
 * an 80 ms playback jitter buffer, barge-in, mute and store synchronization.
 */
export class AudioSessionEngine {
  private config: AudioEngineConfig | null = null;
  private socket: WebSocket | null = null;
  private pendingOpen: PendingSocketOpen | null = null;
  private audioContext: AudioContext | null = null;
  private mediaStream: MediaStream | null = null;
  private micSource: MediaStreamAudioSourceNode | null = null;
  private captureNode: AudioWorkletNode | null = null;
  private captureSink: GainNode | null = null;
  private playbackNode: AudioWorkletNode | null = null;
  private readonly jitterBuffer = new JitterBuffer();
  private pendingPlaybackBytes = new Uint8Array(0);
  private muted = false;
  private endSceneSent = false;
  private connected = false;
  private connecting = false;
  private connectionToken = 0;

  get isMuted(): boolean {
    return this.muted;
  }

  get isConnected(): boolean {
    return this.connected;
  }

  /** Playback jitter buffer state (frames / ms currently queued). */
  get bufferedPlaybackFrames(): number {
    return this.jitterBuffer.size;
  }

  get bufferedPlaybackMs(): number {
    return this.jitterBuffer.bufferedMs;
  }

  get isPlaying(): boolean {
    return this.jitterBuffer.isPlaying;
  }

  async connect(config: AudioEngineConfig): Promise<void> {
    if (this.connecting) {
      throw new AudioEngineError('connection', 'Voice engine is already connecting');
    }
    if (this.socket || this.audioContext || this.connected) {
      await this.disconnect();
    }

    const token = ++this.connectionToken;
    this.connecting = true;
    this.muted = false;
    this.endSceneSent = false;
    useAudioSessionStore.setState({
      connectionState: 'connecting',
      isMicMuted: false,
      isCoachPaused: false,
    });

    try {
      if (typeof AudioContext === 'undefined' || typeof AudioWorkletNode === 'undefined') {
        throw new AudioEngineError('unsupported', 'AudioWorklet is not supported in this browser');
      }

      const audioContext = new AudioContext();
      this.audioContext = audioContext;
      try {
        await audioContext.resume();
      } catch {
        // Resume may require a user gesture; the context still works once the tab is active.
      }
      this.ensureActive(token);

      if (!audioContext.audioWorklet || typeof audioContext.audioWorklet.addModule !== 'function') {
        throw new AudioEngineError('unsupported', 'AudioWorklet is not available');
      }
      try {
        await audioContext.audioWorklet.addModule(workletModuleUrl);
      } catch (error) {
        throw new AudioEngineError('worklet', 'Failed to load the audio worklet module', {
          cause: error,
        });
      }
      this.ensureActive(token);

      if (!navigator.mediaDevices || typeof navigator.mediaDevices.getUserMedia !== 'function') {
        throw new AudioEngineError('microphone', 'Microphone access is not available');
      }
      let stream: MediaStream;
      try {
        stream = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
          video: false,
        });
      } catch (error) {
        throw new AudioEngineError('microphone', 'Microphone access was denied or unavailable', {
          cause: error,
        });
      }
      if (token !== this.connectionToken) {
        for (const track of stream.getTracks()) {
          track.stop();
        }
        this.ensureActive(token);
      }
      this.mediaStream = stream;

      try {
        this.micSource = audioContext.createMediaStreamSource(stream);
        const captureNode = new AudioWorkletNode(audioContext, CAPTURE_PROCESSOR_NAME, {
          numberOfInputs: 1,
          numberOfOutputs: 1,
          channelCount: 1,
          channelCountMode: 'explicit',
        });
        this.captureNode = captureNode;
        captureNode.port.onmessage = (event: MessageEvent) => this.handleCapturedFrame(event.data);
        this.micSource.connect(captureNode);

        // Keep the capture worklet actively pulled without playing the microphone back.
        const captureSink = audioContext.createGain();
        captureSink.gain.value = 0;
        this.captureSink = captureSink;
        captureNode.connect(captureSink);
        captureSink.connect(audioContext.destination);

        const playbackNode = new AudioWorkletNode(audioContext, PLAYBACK_PROCESSOR_NAME, {
          numberOfInputs: 0,
          numberOfOutputs: 1,
          channelCount: 1,
          outputChannelCount: [1],
        });
        this.playbackNode = playbackNode;
        playbackNode.port.onmessage = (event: MessageEvent) =>
          this.handlePlaybackMessage(event.data);
        playbackNode.connect(audioContext.destination);
      } catch (error) {
        throw new AudioEngineError('worklet', 'Failed to initialise audio worklet nodes', {
          cause: error,
        });
      }
      this.ensureActive(token);

      let socket: WebSocket;
      try {
        socket = new WebSocket(config.wsUrl);
      } catch (error) {
        throw new AudioEngineError('websocket', 'Failed to open the voice WebSocket', {
          cause: error,
        });
      }
      socket.binaryType = 'arraybuffer';
      this.socket = socket;
      await this.waitForSocketOpen(socket);
      this.ensureActive(token);

      socket.onmessage = (event: MessageEvent) => this.handleSocketMessage(event.data);
      socket.onclose = (event: CloseEvent) => this.handleSocketClose(event);
      socket.onerror = () => {
        // A close event always follows an error in the browser WebSocket API.
      };

      this.config = config;
      this.connected = true;
      this.connecting = false;
    } catch (error) {
      if (token === this.connectionToken) {
        this.connecting = false;
        await this.teardown();
        useAudioSessionStore.setState({ connectionState: 'error', isCoachPaused: false });
      }
      if (error instanceof AudioEngineError) {
        throw error;
      }
      throw new AudioEngineError('connection', 'Failed to start the voice session', {
        cause: error,
      });
    }
  }

  /**
   * Releases audio nodes, microphone track and WebSocket.
   * Safe to call repeatedly and when not connected.
   */
  async disconnect(): Promise<void> {
    this.connectionToken += 1;
    this.connecting = false;
    this.connected = false;
    this.config = null;
    this.endSceneSent = false;
    this.muted = false;
    const socket = this.socket;
    this.socket = null;
    this.rejectPendingOpen(new AudioEngineError('connection', 'Voice connection was closed'));
    await this.teardown();
    if (socket) {
      this.detachSocket(socket);
      try {
        socket.close(1000, 'client disconnect');
      } catch {
        // Already closing/closed.
      }
    }
    resetAudioSession();
  }

  /**
   * Mutes microphone transmission; playback of director audio is not affected.
   * On the false -> true transition while the socket is open, signals the server with
   * exactly one `audio_stream_end` control event so it can finalize the current turn.
   */
  setMuted(muted: boolean): void {
    const wasMuted = this.muted;
    this.muted = muted;
    useAudioSessionStore.setState({ isMicMuted: muted });
    if (!wasMuted && muted) {
      this.sendJson({ type: 'audio_stream_end' });
    }
  }

  /** Immediately drops the playback jitter buffer and silences the playback worklet. */
  bargeIn(): void {
    this.jitterBuffer.clear();
    this.pendingPlaybackBytes = new Uint8Array(0);
    this.playbackNode?.port.postMessage({ type: 'clear' });
  }

  /** Sends `mode_switch` to switch between actor and coach modes. No-op when not open. */
  sendModeSwitch(mode: VoiceMode): void {
    if (!isOneOf(mode, VOICE_MODES)) {
      return;
    }
    this.sendJson({ type: 'mode_switch', mode });
  }

  /** Sends `end_scene` once per connection. No-op when not open or already sent. */
  sendEndScene(): void {
    if (this.endSceneSent) {
      return;
    }
    if (!this.sendJson({ type: 'end_scene' })) {
      return;
    }
    this.endSceneSent = true;
  }

  private async waitForSocketOpen(socket: WebSocket): Promise<void> {
    await new Promise<void>((resolve, reject) => {
      this.pendingOpen = { socket, resolve, reject };
      socket.onopen = () => {
        if (this.pendingOpen?.socket !== socket) {
          return;
        }
        this.pendingOpen = null;
        socket.onopen = null;
        socket.onclose = null;
        socket.onerror = null;
        resolve();
      };
      socket.onerror = () => {
        // The close event that follows carries the failure code.
      };
      socket.onclose = (event: CloseEvent) => {
        if (this.pendingOpen?.socket !== socket) {
          return;
        }
        this.pendingOpen = null;
        socket.onopen = null;
        socket.onclose = null;
        socket.onerror = null;
        reject(
          new AudioEngineError(
            'websocket',
            event.code
              ? `Voice WebSocket closed before opening (code ${event.code})`
              : 'Voice WebSocket failed to open',
            { wsCloseCode: event.code || undefined },
          ),
        );
      };
    });
  }

  private rejectPendingOpen(error: AudioEngineError): void {
    const pending = this.pendingOpen;
    if (!pending) {
      return;
    }
    this.pendingOpen = null;
    pending.socket.onopen = null;
    pending.socket.onclose = null;
    pending.socket.onerror = null;
    pending.reject(error);
  }

  private detachSocket(socket: WebSocket): void {
    socket.onopen = null;
    socket.onmessage = null;
    socket.onclose = null;
    socket.onerror = null;
  }

  private ensureActive(token: number): void {
    if (token !== this.connectionToken) {
      throw new AudioEngineError('connection', 'Voice connection was cancelled');
    }
  }

  private async teardown(): Promise<void> {
    this.jitterBuffer.clear();
    this.pendingPlaybackBytes = new Uint8Array(0);
    this.rejectPendingOpen(new AudioEngineError('connection', 'Voice connection was closed'));

    const captureNode = this.captureNode;
    const captureSink = this.captureSink;
    const playbackNode = this.playbackNode;
    const micSource = this.micSource;
    const stream = this.mediaStream;
    const audioContext = this.audioContext;
    this.captureNode = null;
    this.captureSink = null;
    this.playbackNode = null;
    this.micSource = null;
    this.mediaStream = null;
    this.audioContext = null;

    if (captureNode) {
      captureNode.port.onmessage = null;
      try {
        captureNode.disconnect();
      } catch {
        // Not connected.
      }
    }
    if (captureSink) {
      try {
        captureSink.disconnect();
      } catch {
        // Not connected.
      }
    }
    if (playbackNode) {
      playbackNode.port.onmessage = null;
      try {
        playbackNode.disconnect();
      } catch {
        // Not connected.
      }
    }
    if (micSource) {
      try {
        micSource.disconnect();
      } catch {
        // Not connected.
      }
    }
    if (stream) {
      for (const track of stream.getTracks()) {
        track.stop();
      }
    }
    if (audioContext) {
      try {
        await audioContext.close();
      } catch {
        // Already closed.
      }
    }
  }

  private handleCapturedFrame(data: unknown): void {
    if (!(data instanceof ArrayBuffer)) {
      return;
    }
    if (this.muted || !this.isSocketOpen()) {
      return;
    }
    this.socket?.send(data);
  }

  private handleSocketMessage(data: unknown): void {
    if (typeof data === 'string') {
      const event = parseControlEvent(data);
      if (!event) {
        return;
      }
      this.handleControlEvent(event);
      return;
    }
    if (data instanceof ArrayBuffer) {
      this.enqueuePlaybackAudio(data);
    }
  }

  private handleControlEvent(event: VoiceControlEvent): void {
    if (event.type === 'session_status') {
      applySessionStatus(event.state);
    } else if (event.type === 'barge_in') {
      this.bargeIn();
    }
    this.config?.onControlEvent(event);
  }

  private enqueuePlaybackAudio(data: ArrayBuffer): void {
    if (data.byteLength === 0) {
      return;
    }
    let bytes: Uint8Array;
    if (this.pendingPlaybackBytes.byteLength === 0) {
      bytes = new Uint8Array(data);
    } else {
      bytes = new Uint8Array(this.pendingPlaybackBytes.byteLength + data.byteLength);
      bytes.set(this.pendingPlaybackBytes, 0);
      bytes.set(new Uint8Array(data), this.pendingPlaybackBytes.byteLength);
      this.pendingPlaybackBytes = new Uint8Array(0);
    }

    // PCM16 mono: only whole 16-bit samples are meaningful.
    const usable = bytes.byteLength - (bytes.byteLength % 2);
    let offset = 0;
    while (usable - offset >= PLAYBACK_FRAME_BYTES) {
      const slice = bytes.slice(offset, offset + PLAYBACK_FRAME_BYTES);
      this.jitterBuffer.push(slice.buffer);
      this.flushPlayback();
      offset += PLAYBACK_FRAME_BYTES;
    }
    if (offset < usable) {
      this.pendingPlaybackBytes = bytes.slice(offset, usable);
    }
  }

  /** Posts every frame released by the jitter gate to the playback worklet as a transferable. */
  private flushPlayback(): void {
    const node = this.playbackNode;
    if (!node) {
      return;
    }
    const frames = this.jitterBuffer.takeReadyFrames();
    for (const frame of frames) {
      node.port.postMessage(frame, [frame]);
    }
  }

  private handlePlaybackMessage(data: unknown): void {
    if (isRecord(data) && data.type === 'drained') {
      this.jitterBuffer.markDrained();
    }
  }

  private isSocketOpen(): boolean {
    return this.socket !== null && this.socket.readyState === WS_READY_STATE_OPEN;
  }

  private sendJson(payload: Record<string, unknown>): boolean {
    if (!this.isSocketOpen()) {
      return false;
    }
    try {
      this.socket?.send(JSON.stringify(payload));
      return true;
    } catch {
      return false;
    }
  }

  private handleSocketClose(event: CloseEvent): void {
    const socket = this.socket;
    if (!socket) {
      return;
    }
    const config = this.config;
    this.socket = null;
    this.config = null;
    const wasConnected = this.connected;
    this.connected = false;
    this.detachSocket(socket);
    void this.teardown();
    if (event.code === 1000) {
      resetAudioSession();
    } else {
      useAudioSessionStore.setState({ connectionState: 'error', isCoachPaused: false });
    }
    if (wasConnected) {
      config?.onSocketClose?.({
        code: event.code,
        reason: event.reason,
        wasClean: event.wasClean,
      });
    }
  }
}
