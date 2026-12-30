import { beforeEach, describe, expect, it } from 'vitest';
import {
  applySessionStatus,
  mapSessionStatus,
  resetAudioSession,
  useAudioSessionStore,
} from './audio-session-store';

describe('audio-session-store', () => {
  beforeEach(() => {
    resetAudioSession();
  });

  it('starts idle with no mute and no coach pause', () => {
    const state = useAudioSessionStore.getState();
    expect(state.connectionState).toBe('idle');
    expect(state.isMicMuted).toBe(false);
    expect(state.isCoachPaused).toBe(false);
  });

  it('maps session_status "live" to live + actor mode', () => {
    expect(mapSessionStatus('live')).toEqual({ connectionState: 'live', isCoachPaused: false });
    applySessionStatus('coach');
    applySessionStatus('live');
    const state = useAudioSessionStore.getState();
    expect(state.connectionState).toBe('live');
    expect(state.isCoachPaused).toBe(false);
  });

  it('maps session_status "coach" to live + coach paused', () => {
    expect(mapSessionStatus('coach')).toEqual({ connectionState: 'live', isCoachPaused: true });
    applySessionStatus('coach');
    const state = useAudioSessionStore.getState();
    expect(state.connectionState).toBe('live');
    expect(state.isCoachPaused).toBe(true);
  });

  it.each(['connecting', 'reconnecting', 'error'] as const)(
    'maps session_status "%s" to the same-named connection state',
    (status) => {
      applySessionStatus('coach');
      applySessionStatus(status);
      const state = useAudioSessionStore.getState();
      expect(state.connectionState).toBe(status);
    },
  );

  it('keeps coach pause flag unchanged for transient statuses', () => {
    applySessionStatus('coach');
    applySessionStatus('reconnecting');
    expect(useAudioSessionStore.getState().isCoachPaused).toBe(true);
    applySessionStatus('live');
    applySessionStatus('error');
    expect(useAudioSessionStore.getState().isCoachPaused).toBe(false);
  });

  it('supports microphone mute and reset', () => {
    const store = useAudioSessionStore.getState();
    store.setMicMuted(true);
    store.setConnectionState('live');
    store.setCoachPaused(true);
    expect(useAudioSessionStore.getState()).toMatchObject({
      connectionState: 'live',
      isMicMuted: true,
      isCoachPaused: true,
    });
    resetAudioSession();
    expect(useAudioSessionStore.getState()).toMatchObject({
      connectionState: 'idle',
      isMicMuted: false,
      isCoachPaused: false,
    });
  });
});
