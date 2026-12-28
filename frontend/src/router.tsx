import type { QueryClient } from '@tanstack/react-query';
import {
  createRootRouteWithContext,
  createRoute,
  createRouter,
  Link,
  Outlet,
  redirect,
} from '@tanstack/react-router';
import { AppShell } from '@/components/layout/AppShell';
import { Card } from '@/components/ui/card';
import { currentUserQueryOptions } from '@/features/auth/auth-queries';
import { LoginPage } from '@/features/auth/LoginPage';
import { HomePage } from '@/features/home/HomePage';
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

const indexRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/',
  beforeLoad: async ({ context }) => {
    const user = await context.queryClient.ensureQueryData(currentUserQueryOptions);
    if (!user) {
      throw redirect({ to: '/login' });
    }
    return { user };
  },
  component: HomePage,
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

const routeTree = rootRoute.addChildren([indexRoute, loginRoute]);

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
