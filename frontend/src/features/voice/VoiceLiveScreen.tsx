import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import type { VoiceControlEvent, VoiceMode } from '@/lib/audio/audio-engine';
import { voiceConnectionLabel } from './voice-utils';

export interface SubtitleLine {
  id: number;
  role: 'PLAYER' | 'DIRECTOR';
  text: string;
  final: boolean;
}

export function appendTranscriptDelta(
  lines: SubtitleLine[],
  event: Extract<VoiceControlEvent, { type: 'transcript_delta' }>,
  nextId: { current: number },
): SubtitleLine[] {
  const last = lines.at(-1);
  if (last && last.role === event.role && !last.final) {
    const updated = { ...last, text: last.text + event.text, final: event.final };
    return [...lines.slice(0, -1), updated];
  }
  if (last && !last.final) {
    const closed = { ...last, final: true };
    return [
      ...lines.slice(0, -1),
      closed,
      { id: nextId.current++, role: event.role, text: event.text, final: event.final },
    ];
  }
  return [
    ...lines,
    { id: nextId.current++, role: event.role, text: event.text, final: event.final },
  ];
}

export function finalizeOpenSubtitles(lines: SubtitleLine[]): SubtitleLine[] {
  if (lines.length === 0) return lines;
  const last = lines.at(-1);
  if (!last || last.final) return lines;
  return [...lines.slice(0, -1), { ...last, final: true }];
}

const ROLE_LABELS: Record<SubtitleLine['role'], string> = {
  PLAYER: 'Игрок',
  DIRECTOR: 'Директор',
};

export function VoiceLiveScreen({
  connectionState,
  isCoachPaused,
  isMicMuted,
  subtitles,
  liveError,
  pendingMode,
  ending,
  onSwitchMode,
  onToggleMute,
  onEndScene,
  onNewScene,
}: {
  connectionState: string;
  isCoachPaused: boolean;
  isMicMuted: boolean;
  subtitles: SubtitleLine[];
  liveError: string | null;
  pendingMode: VoiceMode | null;
  ending: boolean;
  onSwitchMode: (mode: VoiceMode) => void;
  onToggleMute: () => void;
  onEndScene: () => void;
  onNewScene: () => void;
}) {
  const nextMode: VoiceMode = isCoachPaused ? 'ACTOR' : 'COACH';
  const modeLabel = isCoachPaused ? 'Вернуться в сцену' : 'Пауза / Совет режиссёра';

  return (
    <Card className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-lg font-semibold">Голосовая сцена</h2>
          <p role="status" className="text-sm text-[var(--ink-muted)]">
            {liveError ?? voiceConnectionLabel(connectionState)}
          </p>
        </div>
        {liveError && (
          <Button variant="secondary" onClick={onNewScene}>
            Начать новую сцену
          </Button>
        )}
      </div>

      {liveError && (
        <p role="alert" className="rounded-lg border border-[var(--danger)] p-3 text-sm">
          {liveError}
        </p>
      )}

      <div className="flex flex-wrap gap-2">
        <Button
          variant="secondary"
          onClick={() => onSwitchMode(nextMode)}
          disabled={Boolean(liveError) || pendingMode !== null || connectionState !== 'live'}
        >
          {modeLabel}
        </Button>
        <Button
          variant="secondary"
          onClick={onToggleMute}
          disabled={Boolean(liveError)}
          aria-pressed={isMicMuted}
        >
          {isMicMuted ? 'Включить микрофон' : 'Выключить микрофон'}
        </Button>
        <Button variant="secondary" onClick={onEndScene} disabled={Boolean(liveError) || ending}>
          {ending ? 'Завершаем сцену…' : 'Завершить сцену'}
        </Button>
      </div>

      <section aria-label="Субтитры сцены" aria-live="polite" className="space-y-3">
        {subtitles.length === 0 ? (
          <p className="text-sm text-[var(--ink-muted)]">
            Субтитры появятся, когда вы или режиссёр заговорите.
          </p>
        ) : (
          <ol className="space-y-2">
            {subtitles.map((line) => (
              <li
                key={line.id}
                className="rounded-lg border border-[var(--border-subtle)] p-3"
                data-final={line.final ? 'true' : 'false'}
              >
                <p className="text-xs font-semibold text-[var(--ink-muted)]">
                  {ROLE_LABELS[line.role]}
                </p>
                <p className="text-sm whitespace-pre-line wrap-anywhere">{line.text}</p>
              </li>
            ))}
          </ol>
        )}
      </section>
    </Card>
  );
}
