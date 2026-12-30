import { create } from 'zustand';

export type AudioConnectionState = 'idle' | 'connecting' | 'live' | 'reconnecting' | 'error';

/** States carried by the server's `session_status` control event. */
export type VoiceSessionStatusState = 'connecting' | 'live' | 'coach' | 'reconnecting' | 'error';

export interface AudioSessionStore {
  connectionState: AudioConnectionState;
  isMicMuted: boolean;
  isCoachPaused: boolean;
  setConnectionState: (state: AudioConnectionState) => void;
  setMicMuted: (muted: boolean) => void;
  setCoachPaused: (paused: boolean) => void;
  reset: () => void;
}

export interface AudioSessionStatusUpdate {
  connectionState: AudioConnectionState;
  isCoachPaused?: boolean;
}

/**
 * Maps a server `session_status.state` onto ephemeral store fields:
 * - `coach` -> `connectionState: 'live'`, `isCoachPaused: true`
 * - `live` -> `connectionState: 'live'`, `isCoachPaused: false`
 * - `connecting` | `reconnecting` | `error` -> the same-named connection state.
 */
export function mapSessionStatus(state: VoiceSessionStatusState): AudioSessionStatusUpdate {
  switch (state) {
    case 'coach':
      return { connectionState: 'live', isCoachPaused: true };
    case 'live':
      return { connectionState: 'live', isCoachPaused: false };
    case 'connecting':
    case 'reconnecting':
    case 'error':
      return { connectionState: state };
  }
}

const initialState = {
  connectionState: 'idle' as AudioConnectionState,
  isMicMuted: false,
  isCoachPaused: false,
};

/**
 * Ephemeral client state for an active voice roleplay session.
 * AudioWorklet buffers and WebSocket binary streams live outside React in lib/audio/.
 */
export const useAudioSessionStore = create<AudioSessionStore>((set) => ({
  ...initialState,
  setConnectionState: (connectionState) => set({ connectionState }),
  setMicMuted: (isMicMuted) => set({ isMicMuted }),
  setCoachPaused: (isCoachPaused) => set({ isCoachPaused }),
  reset: () => set({ ...initialState }),
}));

/** Applies a `session_status.state` to the store (usable outside React). */
export function applySessionStatus(state: VoiceSessionStatusState): void {
  useAudioSessionStore.setState(mapSessionStatus(state));
}

/** Resets the store to its initial (`idle`) state. */
export function resetAudioSession(): void {
  useAudioSessionStore.getState().reset();
}
