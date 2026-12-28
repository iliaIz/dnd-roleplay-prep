import { getRouteApi, Link } from '@tanstack/react-router';
import { ArrowLeft, ChevronRight, MapIcon, Plus } from 'lucide-react';
import { useState } from 'react';
import { useListCampaigns } from '@/api/generated/endpoints';
import { AppShell } from '@/components/layout/AppShell';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { CampaignForm } from './CampaignForm';

const route = getRouteApi('/campaigns');

export function CampaignsPage() {
  const { user } = route.useRouteContext();
  const search = route.useSearch();
  const page = search.page ?? 0;
  const navigate = route.useNavigate();
  const [creating, setCreating] = useState(false);
  const query = useListCampaigns({ page });
  const campaigns = query.data?.status === 200 ? query.data.data : undefined;

  return (
    <AppShell userDisplayName={user.displayName}>
      <Link to="/" className="inline-flex items-center gap-2 text-sm hover:underline">
        <ArrowLeft className="size-4" aria-hidden="true" />
        На главную
      </Link>
      <div className="my-6 flex flex-wrap items-center justify-between gap-3">
        <h1 id="main-content" tabIndex={-1} className="text-2xl font-bold tracking-tight">
          Кампании
        </h1>
        {!creating && (
          <Button onClick={() => setCreating(true)}>
            <Plus className="size-5" aria-hidden="true" />
            Создать кампанию
          </Button>
        )}
      </div>

      {creating && (
        <Card className="mb-6 space-y-5">
          <h2 className="text-lg font-semibold">Новая кампания</h2>
          <CampaignForm onCancel={() => setCreating(false)} />
        </Card>
      )}

      {query.isPending ? (
        <p role="status">Загружаем кампании…</p>
      ) : query.isError || !campaigns ? (
        <Card role="alert" className="space-y-3">
          <p>Не удалось загрузить кампании.</p>
          <Button variant="secondary" onClick={() => query.refetch()}>
            Повторить
          </Button>
        </Card>
      ) : campaigns.items.length === 0 ? (
        !creating && (
          <Card className="space-y-3 text-center">
            <MapIcon className="mx-auto size-8 text-[var(--accent-brand)]" aria-hidden="true" />
            {page === 0 ? (
              <>
                <h2 className="font-semibold">Кампаний пока нет</h2>
                <p className="text-sm text-[var(--ink-muted)]">
                  Для первой кампании достаточно названия. Законы мира можно добавить позже.
                </p>
              </>
            ) : (
              <>
                <p>На этой странице нет кампаний.</p>
                <Link to="/campaigns" className="underline">
                  К первой странице
                </Link>
              </>
            )}
          </Card>
        )
      ) : (
        <>
          <ul className="grid gap-3 sm:grid-cols-2">
            {campaigns.items.map(({ id, title, tone }) => (
              <li key={id} className="min-w-0">
                <Link
                  to="/campaigns/$campaignId"
                  params={{ campaignId: id }}
                  search={search}
                  className="block h-full rounded-xl"
                >
                  <Card className="flex h-full items-center gap-4 hover:border-[var(--accent-brand)]">
                    <div className="min-w-0 flex-1 space-y-1 wrap-anywhere">
                      <h2 className="font-semibold">{title}</h2>
                      {tone && <p className="text-sm text-[var(--ink-muted)]">{tone}</p>}
                    </div>
                    <ChevronRight
                      className="size-5 shrink-0 text-[var(--accent-brand)]"
                      aria-hidden="true"
                    />
                  </Card>
                </Link>
              </li>
            ))}
          </ul>
          {campaigns.total > campaigns.size && (
            <nav
              aria-label="Страницы кампаний"
              className="mt-6 flex items-center justify-center gap-3 text-sm"
            >
              <Button
                variant="secondary"
                disabled={page === 0}
                onClick={() => navigate({ search: { page: page - 1 } })}
              >
                Назад
              </Button>
              <span>
                {page + 1} из {Math.ceil(campaigns.total / campaigns.size)}
              </span>
              <Button
                variant="secondary"
                disabled={(page + 1) * campaigns.size >= campaigns.total}
                onClick={() => navigate({ search: { page: page + 1 } })}
              >
                Далее
              </Button>
            </nav>
          )}
        </>
      )}
    </AppShell>
  );
}
