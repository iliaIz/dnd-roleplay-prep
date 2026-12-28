import { create } from 'zustand';

export type AudioConnectionState = 'idle' | 'connecting' | 'live' | 'reconnecting' | 'error';

interface AudioSessionStore {
  connectionState: AudioConnectionState;
  isMicMuted: boolean;
  isCoachPaused: boolean;
  setConnectionState: (state: AudioConnectionState) => void;
  setMicMuted: (muted: boolean) => void;
  setCoachPaused: (paused: boolean) => void;
  reset: () => void;
}

/**
 * Ephemeral client state for an active voice roleplay session.
 * AudioWorklet buffers and WebSocket binary streams live outside React in lib/audio/.
 */
export const useAudioSessionStore = create<AudioSessionStore>((set) => ({
  connectionState: 'idle',
  isMicMuted: false,
  isCoachPaused: false,
  setConnectionState: (connectionState) => set({ connectionState }),
  setMicMuted: (isMicMuted) => set({ isMicMuted }),
  setCoachPaused: (isCoachPaused) => set({ isCoachPaused }),
  reset: () =>
    set({
      connectionState: 'idle',
      isMicMuted: false,
      isCoachPaused: false,
    }),
}));
