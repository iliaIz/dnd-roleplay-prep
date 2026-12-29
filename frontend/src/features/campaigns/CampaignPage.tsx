import { getRouteApi, Link } from '@tanstack/react-router';
import { ArrowLeft } from 'lucide-react';
import { useGetCampaign } from '@/api/generated/endpoints';
import { GetCampaignParams } from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { AppShell } from '@/components/layout/AppShell';
import { Button } from '@/components/ui/button';
import { Card } from '@/components/ui/card';
import { CharactersSection } from '@/features/characters/CharactersSection';
import { LoreSearchSection } from '@/features/lore/LoreSearchSection';
import { LoreSection } from '@/features/lore/LoreSection';
import { CampaignForm } from './CampaignForm';

const route = getRouteApi('/campaigns/$campaignId');

export function CampaignPage() {
  const { user } = route.useRouteContext();
  const { campaignId } = route.useParams();
  const search = route.useSearch();
  const valid = GetCampaignParams.safeParse({ campaignId }).success;
  // Start a new draft from a fresh read when returning to the editor.
  const query = useGetCampaign(campaignId, { query: { enabled: valid, gcTime: 0 } });
  const campaign = query.data?.status === 200 ? query.data.data : undefined;
  const missing = !valid || (query.error instanceof ApiError && query.error.status === 404);

  return (
    <AppShell userDisplayName={user.displayName}>
      <Link
        to="/campaigns"
        search={search}
        className="inline-flex items-center gap-2 text-sm hover:underline"
      >
        <ArrowLeft className="size-4" aria-hidden="true" />
        Все кампании
      </Link>
      <h1
        id="main-content"
        tabIndex={-1}
        className="my-6 wrap-anywhere text-2xl font-bold tracking-tight"
      >
        {missing ? 'Кампания не найдена' : (campaign?.title ?? 'Кампания')}
      </h1>
      {!missing && (
        <>
          <Card>
            {campaign ? (
              <CampaignForm
                key={campaignId}
                campaign={campaign}
                reload={async () => {
                  const result = await query.refetch();
                  if (result.isSuccess && result.data.status === 200) return result.data.data;
                }}
              />
            ) : query.isPending ? (
              <p role="status">Загружаем кампанию…</p>
            ) : (
              <div role="alert" className="space-y-3">
                <p>Не удалось загрузить кампанию.</p>
                <Button variant="secondary" onClick={() => query.refetch()}>
                  Повторить
                </Button>
              </div>
            )}
          </Card>
          {campaign && (
            <>
              <LoreSection campaignId={campaign.id} />
              <LoreSearchSection campaignId={campaign.id} />
              <CharactersSection campaignId={campaign.id} />
            </>
          )}
        </>
      )}
    </AppShell>
  );
}
