import { getRouteApi, Link, useNavigate } from '@tanstack/react-router';
import { BookOpen, ChevronRight, Compass, MapIcon, MessageSquareText, Target } from 'lucide-react';
import { useState } from 'react';
import { getGetCurrentUserQueryKey, useLogout } from '@/api/generated/endpoints';
import { AppShell } from '@/components/layout/AppShell';
import { Card } from '@/components/ui/card';
import { readLastCharacter } from '@/features/characters/character-utils';
import { queryClient } from '@/lib/query-client';

const homeRoute = getRouteApi('/');

const upcomingModes = [
  {
    icon: MessageSquareText,
    title: 'Блиц-настройка',
    description: 'Короткие вопросы режиссёра и ответы строго от лица персонажа.',
  },
  {
    icon: Compass,
    title: 'Этюд / Дилемма',
    description: 'Голосовая сцена с NPC, которая бьёт в слабости и принципы героя.',
  },
  {
    icon: Target,
    title: 'Задачки на отыгрыш',
    description: 'Микро-цели на ближайшую сессию за столом.',
  },
];

function cheatSheetCard(hasLastCharacter: boolean) {
  return (
    <Card className="flex h-full items-center gap-4 hover:border-[var(--accent-brand)]">
      <BookOpen className="size-6 shrink-0 text-[var(--accent-brand)]" aria-hidden="true" />
      <div className="flex-1">
        <h2 className="font-semibold">Шпаргалка перед игрой</h2>
        <p className="text-sm text-[var(--ink-muted)]">
          {hasLastCharacter
            ? 'Вернуться к последнему открытому персонажу.'
            : 'Якоря персонажа, голос и актуальные крючки на одном экране.'}
        </p>
      </div>
      <ChevronRight className="size-5 shrink-0" aria-hidden="true" />
    </Card>
  );
}

export function HomePage() {
  const { user } = homeRoute.useRouteContext();
  const navigate = useNavigate();
  const [logoutError, setLogoutError] = useState(false);
  const [lastCharacter] = useState(readLastCharacter);

  const logout = useLogout({
    mutation: {
      onSuccess: async () => {
        queryClient.removeQueries();
        queryClient.setQueryData(getGetCurrentUserQueryKey(), null);
        await navigate({ to: '/login', replace: true });
      },
      onError: () => {
        setLogoutError(true);
      },
    },
  });

  const handleLogout = () => {
    setLogoutError(false);
    logout.mutate();
  };

  return (
    <AppShell
      userDisplayName={user.displayName}
      onLogout={handleLogout}
      isLoggingOut={logout.isPending}
    >
      <section className="space-y-2">
        <h1 id="main-content" tabIndex={-1} className="text-2xl font-bold tracking-tight">
          С возвращением, {user.displayName}
        </h1>
        <p className="max-w-2xl text-sm text-[var(--ink-muted)]">
          Кампании, лор и персонажи уже доступны, а новые режимы подготовки появятся на следующих
          этапах.
        </p>
      </section>

      {logoutError && (
        <p role="alert" className="mt-4 text-sm text-[var(--danger)]">
          Не удалось выйти из сессии. Попробуйте ещё раз.
        </p>
      )}

      <div className="mt-6 grid gap-4 sm:grid-cols-2">
        <Link to="/campaigns" className="block rounded-xl">
          <Card className="flex h-full items-center gap-4 hover:border-[var(--accent-brand)]">
            <MapIcon className="size-6 shrink-0 text-[var(--accent-brand)]" aria-hidden="true" />
            <div className="flex-1">
              <h2 className="font-semibold">Кампании</h2>
              <p className="text-sm text-[var(--ink-muted)]">Тон, законы мира, табу и атмосфера.</p>
            </div>
            <ChevronRight className="size-5 shrink-0" aria-hidden="true" />
          </Card>
        </Link>
        {lastCharacter ? (
          <Link
            to="/characters/$characterId/cheat-sheet"
            params={{ characterId: lastCharacter.characterId }}
            search={{ campaignId: lastCharacter.campaignId }}
            className="block rounded-xl"
          >
            {cheatSheetCard(true)}
          </Link>
        ) : (
          <Link to="/campaigns" className="block rounded-xl">
            {cheatSheetCard(false)}
          </Link>
        )}
      </div>

      <section aria-labelledby="upcoming-modes-heading" className="mt-8 space-y-4">
        <h2 id="upcoming-modes-heading" className="text-base font-semibold">
          Что будет в мастерской
        </h2>
        <ul className="grid gap-4 sm:grid-cols-2">
          {upcomingModes.map((mode) => (
            <li key={mode.title}>
              <Card className="h-full space-y-2">
                <div className="flex items-center gap-2">
                  <mode.icon className="h-5 w-5 text-[var(--accent-brand)]" aria-hidden="true" />
                  <h3 className="text-base font-semibold">{mode.title}</h3>
                </div>
                <p className="text-sm text-[var(--ink-muted)]">{mode.description}</p>
                <p className="text-xs font-medium text-[var(--ink-muted)]">Скоро</p>
              </Card>
            </li>
          ))}
        </ul>
      </section>
    </AppShell>
  );
}
