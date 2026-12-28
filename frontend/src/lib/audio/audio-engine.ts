export interface AudioEngineConfig {
  wsUrl: string;
  onControlEvent: (event: unknown) => void;
}

/**
 * Isolated AudioWorklet + binary WebSocket boundary outside React render tree.
 * Full PCM16 capture/playback implementation lands in Stage 4.
 */
export interface AudioSessionEngine {
  connect(config: AudioEngineConfig): Promise<void>;
  disconnect(): Promise<void>;
  setMuted(muted: boolean): void;
  bargeIn(): void;
}
