import { getRouteApi, Link } from '@tanstack/react-router';
import { ArrowLeft, ClipboardList, MessageSquareText, Pencil, Pin } from 'lucide-react';
import { useEffect } from 'react';
import { useGetCheatSheet } from '@/api/generated/endpoints';
import type { Character, CheatSheet } from '@/api/generated/models';
import { GetCheatSheetParams } from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { AppShell } from '@/components/layout/AppShell';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { LORE_ENTRY_TYPE_LABELS } from '@/features/lore/lore-utils';
import { CHALLENGE_STATUS_LABELS } from '@/features/prep/prep-utils';
import { rememberLastCharacter } from './character-utils';

const route = getRouteApi('/characters/$characterId/cheat-sheet');

const linkButtonClass =
  'inline-flex min-h-12 items-center justify-center gap-2 rounded-lg border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-4 py-2.5 text-sm font-semibold text-[var(--ink-primary)] hover:opacity-90';

export function CheatSheetPage() {
  const { user } = route.useRouteContext();
  const { characterId } = route.useParams();
  const { campaignId } = route.useSearch();
  const valid = GetCheatSheetParams.safeParse({ campaignId, characterId }).success;
  const query = useGetCheatSheet(campaignId ?? '', characterId, {
    query: { enabled: valid, gcTime: 0 },
  });
  const sheet = query.data?.status === 200 ? query.data.data : undefined;
  const missing = !valid || (query.error instanceof ApiError && query.error.status === 404);

  useEffect(() => {
    // Only remember a character after its cheat sheet actually loaded, so a broken link cannot overwrite the home shortcut.
    if (sheet && campaignId) rememberLastCharacter(campaignId, characterId);
  }, [sheet, campaignId, characterId]);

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
            ? 'Шпаргалка не найдена'
            : sheet
              ? `Шпаргалка: ${sheet.character.name}`
              : 'Шпаргалка'}
        </h1>
        {!missing && sheet && (
          <div className="flex flex-wrap gap-2">
            <Link
              to="/characters/$characterId/prep"
              params={{ characterId }}
              search={{ campaignId: sheet.campaign.id }}
              className={linkButtonClass}
            >
              <MessageSquareText className="size-4" aria-hidden="true" />
              Подготовка к игре
            </Link>
            <Link
              to="/characters/$characterId"
              params={{ characterId }}
              search={{ campaignId: sheet.campaign.id }}
              className={linkButtonClass}
            >
              <Pencil className="size-4" aria-hidden="true" />
              Редактировать персонажа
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
          <p role="status">Загружаем шпаргалку…</p>
        </Card>
      ) : query.isError || !sheet ? (
        <Card role="alert" className="space-y-3">
          <p>Не удалось загрузить шпаргалку.</p>
          <Button variant="secondary" onClick={() => query.refetch()}>
            Повторить
          </Button>
        </Card>
      ) : (
        <CheatSheetContent sheet={sheet} />
      )}
    </AppShell>
  );
}

function CheatSheetContent({ sheet }: { sheet: CheatSheet }) {
  const { character, campaign, pinnedLore, activeChallenges } = sheet;
  return (
    <div className="space-y-6">
      <p className="text-sm text-[var(--ink-muted)]">
        {character.archetype || 'Архетип не указан'} · версия персонажа {character.version}
      </p>

      <div className="grid gap-6 lg:grid-cols-2">
        <CoreIdentityCard character={character} />
        <VoiceProfileCard character={character} />
      </div>
      <SessionStateCard character={character} />

      <section aria-labelledby="cheat-sheet-campaign-heading">
        <Card className="space-y-4">
          <div className="flex items-center gap-2">
            <ClipboardList className="size-5 text-[var(--accent-brand)]" aria-hidden="true" />
            <h2 id="cheat-sheet-campaign-heading" className="text-lg font-semibold">
              Сводка кампании
            </h2>
          </div>
          <dl className="grid gap-4 sm:grid-cols-2">
            <TextField label="Название кампании" value={campaign.title} />
            <TextField label="Тон" value={campaign.tone} />
          </dl>
          <div className="grid gap-5 lg:grid-cols-3">
            <ListField title="Законы мира" items={campaign.worldLaws.laws} />
            <ListField title="Табу" items={campaign.worldLaws.taboos} />
            <TextField label="Атмосфера" value={campaign.worldLaws.atmosphere} />
          </div>
        </Card>
      </section>

      <section aria-labelledby="cheat-sheet-lore-heading">
        <Card className="space-y-4">
          <h2 id="cheat-sheet-lore-heading" className="text-lg font-semibold">
            Закреплённый лор
          </h2>
          {pinnedLore.length === 0 ? (
            <div className="space-y-1 py-2 text-center">
              <h3 className="font-semibold">Закреплённых записей нет</h3>
              <p className="text-sm text-[var(--ink-muted)]">
                Закрепите записи лора в кампании, чтобы они попадали в шпаргалку перед игрой.
              </p>
            </div>
          ) : (
            <ul className="space-y-3">
              {pinnedLore.map((entry) => (
                <li key={entry.id}>
                  <article className="space-y-2 rounded-lg border border-[var(--border-subtle)] p-4">
                    <div className="flex flex-wrap items-start justify-between gap-3">
                      <div className="flex min-w-0 flex-wrap items-center gap-2">
                        <h3 className="font-semibold wrap-anywhere">{entry.title}</h3>
                        <span className="rounded-md border border-[var(--border-subtle)] px-2 py-0.5 text-xs font-medium text-[var(--ink-muted)]">
                          {LORE_ENTRY_TYPE_LABELS[entry.entryType]}
                        </span>
                        {entry.pinned && (
                          <span className="inline-flex items-center gap-1 rounded-full bg-[var(--accent-brand)] px-2 py-0.5 text-xs font-semibold text-[var(--accent-brand-ink)]">
                            <Pin className="size-3" aria-hidden="true" />
                            Закреплено
                          </span>
                        )}
                      </div>
                      {entry.tags.length > 0 && (
                        <ul
                          aria-label={`Теги записи «${entry.title}»`}
                          className="flex flex-wrap gap-2 text-xs"
                        >
                          {entry.tags.map((tag) => (
                            <li
                              key={tag}
                              className="rounded-full bg-[var(--surface-muted)] px-2 py-0.5 text-[var(--ink-muted)]"
                            >
                              #{tag}
                            </li>
                          ))}
                        </ul>
                      )}
                    </div>
                    {entry.content ? (
                      <p className="text-sm whitespace-pre-line text-[var(--ink-muted)] wrap-anywhere">
                        {entry.content}
                      </p>
                    ) : (
                      <p className="text-sm text-[var(--ink-muted)]">Содержание не заполнено.</p>
                    )}
                  </article>
                </li>
              ))}
            </ul>
          )}
        </Card>
      </section>

      <section aria-labelledby="cheat-sheet-challenges-heading">
        <Card className="space-y-4">
          <h2 id="cheat-sheet-challenges-heading" className="text-lg font-semibold">
            Задачки на отыгрыш
          </h2>
          {activeChallenges.length === 0 ? (
            <div className="space-y-2 py-2 text-center">
              <h3 className="font-semibold">Активных задачек пока нет</h3>
              <p className="text-sm text-[var(--ink-muted)]">
                Сгенерируйте задачки или разберите сцену в разделе подготовки персонажа.
              </p>
              <Link
                to="/characters/$characterId/prep"
                params={{ characterId: character.id }}
                search={{ campaignId: campaign.id }}
                className="inline-flex text-sm font-semibold text-[var(--accent-brand)] hover:underline"
              >
                Перейти к подготовке
              </Link>
            </div>
          ) : (
            <ul className="space-y-3">
              {activeChallenges.map((challenge) => (
                <li key={challenge.id}>
                  <article className="space-y-1 rounded-lg border border-[var(--border-subtle)] p-4">
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <h3 className="font-semibold wrap-anywhere">{challenge.title}</h3>
                      <span className="rounded-md border border-[var(--border-subtle)] px-2 py-0.5 text-xs font-medium text-[var(--ink-muted)]">
                        {CHALLENGE_STATUS_LABELS[challenge.status]}
                      </span>
                    </div>
                    <p className="text-sm text-[var(--ink-muted)] wrap-anywhere">
                      {challenge.triggerCue}
                    </p>
                  </article>
                </li>
              ))}
            </ul>
          )}
        </Card>
      </section>
    </div>
  );
}

function CoreIdentityCard({ character }: { character: Character }) {
  const { goal, wound, principles, fears, antiPatterns } = character.coreIdentity;
  return (
    <section aria-labelledby="cheat-sheet-core-identity-heading" className="h-full">
      <Card className="h-full space-y-4">
        <h2 id="cheat-sheet-core-identity-heading" className="text-lg font-semibold">
          Ядро личности
        </h2>
        <dl className="space-y-3">
          <TextField label="Цель" value={goal} />
          <TextField label="Рана" value={wound} />
        </dl>
        <div className="grid gap-4 sm:grid-cols-3">
          <ListField title="Принципы" items={principles} />
          <ListField title="Страхи" items={fears} />
          <ListField title="Антипаттерны" items={antiPatterns} />
        </div>
      </Card>
    </section>
  );
}

function VoiceProfileCard({ character }: { character: Character }) {
  const { pace, favoritePhrases, verbalTics, physicalHabits } = character.voiceProfile;
  return (
    <section aria-labelledby="cheat-sheet-voice-profile-heading" className="h-full">
      <Card className="h-full space-y-4">
        <h2 id="cheat-sheet-voice-profile-heading" className="text-lg font-semibold">
          Голос персонажа
        </h2>
        <TextField label="Темп и манера речи" value={pace} />
        <div className="grid gap-4 sm:grid-cols-3">
          <ListField title="Любимые фразы" items={favoritePhrases} />
          <ListField title="Речевые тики" items={verbalTics} />
          <ListField title="Физические привычки" items={physicalHabits} />
        </div>
      </Card>
    </section>
  );
}

function SessionStateCard({ character }: { character: Character }) {
  const { emotionalTone, activeHooks } = character.sessionState;
  return (
    <section aria-labelledby="cheat-sheet-session-state-heading">
      <Card className="space-y-4">
        <h2 id="cheat-sheet-session-state-heading" className="text-lg font-semibold">
          Состояние сессии
        </h2>
        <TextField label="Эмоциональный тон" value={emotionalTone} />
        <ListField title="Активные крючки" items={activeHooks} />
      </Card>
    </section>
  );
}

function TextField({ label, value }: { label: string; value: string }) {
  return (
    <div className="space-y-1">
      <dt className="text-sm font-medium text-[var(--ink-muted)]">{label}</dt>
      <dd className="wrap-anywhere whitespace-pre-line">
        {value.trim() ? value : <span className="text-[var(--ink-muted)]">Не указано</span>}
      </dd>
    </div>
  );
}

function keyedItems(title: string, items: readonly string[]) {
  const counts = new Map<string, number>();
  return items.map((value) => {
    const occurrence = counts.get(value) ?? 0;
    counts.set(value, occurrence + 1);
    return { key: `${title}-${value}-${occurrence}`, value };
  });
}

function ListField({ title, items }: { title: string; items: readonly string[] }) {
  return (
    <div className="space-y-1.5">
      <h3 className="text-sm font-medium">{title}</h3>
      {items.length === 0 ? (
        <p className="text-sm text-[var(--ink-muted)]">Не заполнено</p>
      ) : (
        <ul className="list-disc space-y-1 pl-5 text-sm">
          {keyedItems(title, items).map(({ key, value }) => (
            <li key={key} className="wrap-anywhere">
              {value}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
