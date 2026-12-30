import { getRouteApi, Link } from '@tanstack/react-router';
import { ArrowLeft, Compass } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { useCreateVoiceScene, useGetCharacter } from '@/api/generated/endpoints';
import { GetCharacterParams } from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { AppShell } from '@/components/layout/AppShell';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { rememberLastCharacter } from '@/features/characters/character-utils';
import {
  AudioSessionEngine,
  type AudioSocketCloseInfo,
  type VoiceControlEvent,
  type VoiceMode,
} from '@/lib/audio/audio-engine';
import { useAudioSessionStore } from '@/lib/audio/audio-session-store';
import {
  appendTranscriptDelta,
  finalizeOpenSubtitles,
  type SubtitleLine,
  VoiceLiveScreen,
} from './VoiceLiveScreen';
import { VoicePostScene } from './VoicePostScene';
import {
  isAudioWorkletSupported,
  voiceSocketCloseMessage,
  voiceStartErrorMessage,
  voiceWsUrl,
  WORKLET_UNSUPPORTED_MESSAGE,
} from './voice-utils';

const route = getRouteApi('/characters/$characterId/voice');

const linkButtonClass =
  'inline-flex min-h-12 items-center justify-center gap-2 rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-4 py-2.5 text-sm font-semibold text-[var(--ink-primary)] hover:opacity-90';

export function VoicePage() {
  const { user } = route.useRouteContext();
  const { characterId } = route.useParams();
  const { campaignId } = route.useSearch();
  const valid = GetCharacterParams.safeParse({ campaignId, characterId }).success;
  const query = useGetCharacter(campaignId ?? '', characterId, {
    query: { enabled: valid, gcTime: 0 },
  });
  const character = query.data?.status === 200 ? query.data.data : undefined;
  const missing = !valid || (query.error instanceof ApiError && query.error.status === 404);

  useEffect(() => {
    if (character && campaignId) rememberLastCharacter(campaignId, characterId);
  }, [character, campaignId, characterId]);

  return (
    <AppShell userDisplayName={user.displayName}>
      {campaignId ? (
        <Link
          to="/campaigns/$campaignId"
          params={{ campaignId }}
          className="inline-flex items-center gap-2 text-sm hover:underline"
        >
          <ArrowLeft className="size-4" aria-hidden="true" />К кампании
        </Link>
      ) : (
        <Link to="/campaigns" className="inline-flex items-center gap-2 text-sm hover:underline">
          <ArrowLeft className="size-4" aria-hidden="true" />
          Все кампании
        </Link>
      )}

      <div className="my-6 flex flex-wrap items-center justify-between gap-3">
        <h1
          id="main-content"
          tabIndex={-1}
          className="wrap-anywhere text-2xl font-bold tracking-tight"
        >
          {missing
            ? 'Персонаж не найден'
            : character
              ? `Голосовая сцена: ${character.name}`
              : 'Голосовая сцена'}
        </h1>
        {!missing && character && campaignId && (
          <div className="flex flex-wrap gap-2">
            <Link
              to="/characters/$characterId"
              params={{ characterId }}
              search={{ campaignId }}
              className={linkButtonClass}
            >
              <ArrowLeft className="size-4" aria-hidden="true" />К персонажу
            </Link>
            <Link
              to="/characters/$characterId/prep"
              params={{ characterId }}
              search={{ campaignId }}
              className={linkButtonClass}
            >
              <Compass className="size-5" aria-hidden="true" />
              Подготовка
            </Link>
          </div>
        )}
      </div>

      {missing ? (
        <Card className="space-y-3">
          <p>Персонаж или кампания не найдены. Возможно, ссылка устарела.</p>
          <Link to="/campaigns" className={linkButtonClass}>
            Все кампании
          </Link>
        </Card>
      ) : query.isPending ? (
        <Card>
          <p role="status">Загружаем персонажа…</p>
        </Card>
      ) : query.isError || !character ? (
        <Card role="alert" className="space-y-3">
          <p>Не удалось загрузить персонажа.</p>
          <Button variant="secondary" onClick={() => query.refetch()}>
            Повторить
          </Button>
        </Card>
      ) : (
        campaignId && <VoiceScene campaignId={campaignId} characterId={characterId} />
      )}
    </AppShell>
  );
}

function VoiceScene({ campaignId, characterId }: { campaignId: string; characterId: string }) {
  const [phase, setPhase] = useState<'start' | 'live' | 'post'>('start');
  const [starting, setStarting] = useState(false);
  const [startError, setStartError] = useState<string | null>(null);
  const [liveError, setLiveError] = useState<string | null>(null);
  const [endedSessionId, setEndedSessionId] = useState<string | null>(null);
  const [subtitles, setSubtitles] = useState<SubtitleLine[]>([]);
  const [pendingMode, setPendingMode] = useState<VoiceMode | null>(null);
  const [ending, setEnding] = useState(false);
  const engineRef = useRef<AudioSessionEngine | null>(null);
  const nextLineIdRef = useRef(0);

  const connectionState = useAudioSessionStore((state) => state.connectionState);
  const isMicMuted = useAudioSessionStore((state) => state.isMicMuted);
  const isCoachPaused = useAudioSessionStore((state) => state.isCoachPaused);

  const createVoiceScene = useCreateVoiceScene();

  useEffect(
    () => () => {
      const engine = engineRef.current;
      engineRef.current = null;
      if (engine) void engine.disconnect();
    },
    [],
  );

  useEffect(() => {
    if (phase !== 'live') return;
    const handlePageHide = () => {
      engineRef.current?.sendEndScene();
    };
    window.addEventListener('pagehide', handlePageHide);
    window.addEventListener('beforeunload', handlePageHide);
    return () => {
      window.removeEventListener('pagehide', handlePageHide);
      window.removeEventListener('beforeunload', handlePageHide);
    };
  }, [phase]);

  const resetToStart = () => {
    const engine = engineRef.current;
    engineRef.current = null;
    if (engine) void engine.disconnect();
    setPhase('start');
    setStartError(null);
    setLiveError(null);
    setEndedSessionId(null);
    setSubtitles([]);
    setPendingMode(null);
    setEnding(false);
    nextLineIdRef.current = 0;
  };

  const handleStart = async () => {
    if (starting) return;
    setStartError(null);
    setLiveError(null);
    if (!isAudioWorkletSupported()) {
      setStartError(WORKLET_UNSUPPORTED_MESSAGE);
      return;
    }
    setStarting(true);
    try {
      const response = await createVoiceScene.mutateAsync({ campaignId, characterId });
      if (response.status !== 201) {
        throw new Error('Unexpected create voice scene response');
      }
      const createdId = response.data.id;
      setSubtitles([]);
      nextLineIdRef.current = 0;
      setPendingMode(null);
      setEnding(false);

      const engine = new AudioSessionEngine();
      engineRef.current = engine;

      const onControlEvent = (event: VoiceControlEvent) => {
        if (event.type === 'transcript_delta') {
          setSubtitles((current) => appendTranscriptDelta(current, event, nextLineIdRef));
        } else if (event.type === 'barge_in') {
          setSubtitles((current) => finalizeOpenSubtitles(current));
        } else if (event.type === 'mode_switch') {
          useAudioSessionStore.getState().setCoachPaused(event.mode === 'COACH');
          setPendingMode(null);
        }
      };
      const onSocketClose = (info: AudioSocketCloseInfo) => {
        if (info.code === 1000) {
          engineRef.current = null;
          setEndedSessionId(createdId);
          setPhase('post');
        } else {
          setLiveError(voiceSocketCloseMessage(info.code));
          setPendingMode(null);
          setEnding(false);
        }
      };

      await engine.connect({
        wsUrl: voiceWsUrl(createdId),
        onControlEvent,
        onSocketClose,
      });
      setPhase('live');
    } catch (error) {
      const engine = engineRef.current;
      engineRef.current = null;
      if (engine) void engine.disconnect();
      setStartError(voiceStartErrorMessage(error));
    } finally {
      setStarting(false);
    }
  };

  if (phase === 'post' && endedSessionId) {
    return (
      <VoicePostScene
        campaignId={campaignId}
        characterId={characterId}
        sessionId={endedSessionId}
        onNewScene={resetToStart}
      />
    );
  }

  if (phase === 'live') {
    return (
      <VoiceLiveScreen
        connectionState={connectionState}
        isCoachPaused={isCoachPaused}
        isMicMuted={isMicMuted}
        subtitles={subtitles}
        liveError={liveError}
        pendingMode={pendingMode}
        ending={ending}
        onSwitchMode={(mode) => {
          setPendingMode(mode);
          engineRef.current?.sendModeSwitch(mode);
        }}
        onToggleMute={() => {
          engineRef.current?.setMuted(!isMicMuted);
        }}
        onEndScene={() => {
          setEnding(true);
          engineRef.current?.sendEndScene();
        }}
        onNewScene={resetToStart}
      />
    );
  }

  return (
    <Card className="space-y-4">
      <div className="flex items-center gap-2">
        <Compass className="size-5 text-[var(--accent-brand)]" aria-hidden="true" />
        <h2 className="text-lg font-semibold">Этюд / Дилемма</h2>
      </div>
      <p className="text-sm text-[var(--ink-muted)]">
        Голосовая сцена с NPC, которая бьёт в слабости и принципы героя. Для запуска нужны микрофон
        и поддержка AudioWorklet в браузере.
      </p>
      <Button onClick={handleStart} disabled={starting}>
        {starting ? 'Подключаемся…' : startError ? 'Повторить запуск' : 'Начать сцену'}
      </Button>
      {startError && (
        <p
          role="alert"
          className="rounded-lg border border-[var(--danger)] p-3 text-sm text-[var(--danger)]"
        >
          {startError}
        </p>
      )}
    </Card>
  );
}
