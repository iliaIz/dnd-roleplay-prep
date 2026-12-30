import type { QueryClient } from '@tanstack/react-query';
import {
  createRootRouteWithContext,
  createRoute,
  createRouter,
  Link,
  Outlet,
  redirect,
} from '@tanstack/react-router';
import { GetCharacterParams, ListCampaignsQueryParams } from '@/api/generated/zod/index.zod';
import { AppShell } from '@/components/layout/AppShell';
import { Card } from '@/components/ui/card';
import { currentUserQueryOptions } from '@/features/auth/auth-queries';
import { LoginPage } from '@/features/auth/LoginPage';
import { CampaignPage } from '@/features/campaigns/CampaignPage';
import { CampaignsPage } from '@/features/campaigns/CampaignsPage';
import { CharacterPage } from '@/features/characters/CharacterPage';
import { CheatSheetPage } from '@/features/characters/CheatSheetPage';
import { HomePage } from '@/features/home/HomePage';
import { PrepPage } from '@/features/prep/PrepPage';
import { VoicePage } from '@/features/voice/VoicePage';
import { queryClient } from '@/lib/query-client';

interface RouterContext {
  queryClient: QueryClient;
}

function NotFoundPage() {
  return (
    <AppShell>
      <Card className="mx-auto w-full max-w-md space-y-4 text-center">
        <h1 id="main-content" tabIndex={-1} className="text-xl font-bold">
          Страница не найдена
        </h1>
        <p className="text-sm text-[var(--ink-muted)]">
          Возможно, ссылка устарела или содержит опечатку.
        </p>
        <Link
          to="/"
          className="inline-flex min-h-12 items-center justify-center rounded-lg bg-[var(--accent-brand)] px-4 text-sm font-semibold text-[var(--accent-brand-ink)] hover:opacity-90"
        >
          На главную
        </Link>
      </Card>
    </AppShell>
  );
}

const rootRoute = createRootRouteWithContext<RouterContext>()({
  component: Outlet,
  notFoundComponent: NotFoundPage,
});

async function requireUser({ context }: { context: RouterContext }) {
  const user = await context.queryClient.ensureQueryData(currentUserQueryOptions);
  if (!user) {
    throw redirect({ to: '/login' });
  }
  return { user };
}

const indexRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/',
  beforeLoad: requireUser,
  component: HomePage,
});

function campaignSearch(search: Record<string, unknown>): { page?: number } {
  const page = ListCampaignsQueryParams.shape.page.safeParse(search.page);
  return page.success && page.data ? { page: page.data } : {};
}

const campaignsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/campaigns',
  beforeLoad: requireUser,
  validateSearch: campaignSearch,
  component: CampaignsPage,
});

const campaignRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/campaigns/$campaignId',
  beforeLoad: requireUser,
  validateSearch: campaignSearch,
  component: CampaignPage,
});

function characterSearch(search: Record<string, unknown>): { campaignId?: string } {
  const campaignId = GetCharacterParams.shape.campaignId.safeParse(search.campaignId);
  return campaignId.success ? { campaignId: campaignId.data } : {};
}

const characterRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/characters/$characterId',
  beforeLoad: requireUser,
  validateSearch: characterSearch,
  component: CharacterPage,
});

const cheatSheetRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/characters/$characterId/cheat-sheet',
  beforeLoad: requireUser,
  validateSearch: characterSearch,
  component: CheatSheetPage,
});

const prepRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/characters/$characterId/prep',
  beforeLoad: requireUser,
  validateSearch: characterSearch,
  component: PrepPage,
});

const voiceRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/characters/$characterId/voice',
  beforeLoad: requireUser,
  validateSearch: characterSearch,
  component: VoicePage,
});

const loginRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/login',
  validateSearch: (search: Record<string, unknown>): { error?: string } => ({
    error: typeof search.error === 'string' ? search.error : undefined,
  }),
  beforeLoad: async ({ context }) => {
    const user = await context.queryClient.ensureQueryData(currentUserQueryOptions);
    if (user) {
      throw redirect({ to: '/' });
    }
  },
  component: LoginRouteComponent,
});

function LoginRouteComponent() {
  const search = loginRoute.useSearch();
  return <LoginPage oauthError={search.error === 'oauth2'} />;
}

const routeTree = rootRoute.addChildren([
  indexRoute,
  loginRoute,
  campaignsRoute,
  campaignRoute,
  characterRoute,
  cheatSheetRoute,
  prepRoute,
  voiceRoute,
]);

export const router = createRouter({
  routeTree,
  context: { queryClient },
  defaultPreload: 'intent',
  scrollRestoration: true,
});

declare module '@tanstack/react-router' {
  interface Register {
    router: typeof router;
  }
}
