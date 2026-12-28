import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createMemoryHistory, createRouter, RouterProvider } from '@tanstack/react-router';
import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getGetCurrentUserQueryKey } from '@/api/generated/endpoints';
import type { Campaign } from '@/api/generated/models';
import { router } from '@/router';

const campaign: Campaign = {
  id: 'a7e7e0ca-6347-47cb-9e93-eab4fea56f35',
  title: 'Гавань',
  tone: 'Сказка',
  version: 3,
  worldLaws: { schemaVersion: 1, laws: ['Прилив в полночь'], taboos: [], atmosphere: 'Туман' },
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-02T00:00:00Z',
};
const path = `/campaigns/${campaign.id}`;
const button = (name: string) => screen.getByRole('button', { name });
const input = (name: string) => screen.getByRole('textbox', { name });
const request = vi.fn<typeof fetch>();
const emptyLorePage = () => Response.json({ items: [], page: 0, size: 20, total: 0 });
const emptyCharactersPage = () => Response.json({ items: [], page: 0, size: 20, total: 0 });

function openPage(url: string) {
  vi.stubGlobal('scrollTo', vi.fn());
  vi.stubGlobal('fetch', request);
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  queryClient.setQueryData(getGetCurrentUserQueryKey(), { displayName: 'Игрок' });
  const testRouter = createRouter({
    routeTree: router.routeTree,
    history: createMemoryHistory({ initialEntries: [url] }),
    context: { queryClient },
  });
  render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={testRouter} />
    </QueryClientProvider>,
  );
  return userEvent.setup();
}

afterEach(() => {
  request.mockReset();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('Campaigns', () => {
  it('validates a new campaign and sends only the trimmed create fields with structured world laws', async () => {
    request
      .mockResolvedValueOnce(Response.json({ items: [], page: 0, size: 20, total: 0 }))
      .mockResolvedValueOnce(Response.json(campaign, { status: 201 }))
      .mockResolvedValueOnce(Response.json(campaign))
      .mockResolvedValueOnce(emptyLorePage())
      .mockResolvedValueOnce(emptyCharactersPage());
    const user = openPage('/campaigns');
    await screen.findByText('Кампаний пока нет');
    await user.click(button('Создать кампанию'));
    await user.type(input('Название'), '   ');
    await user.click(button('Создать кампанию'));
    expect(await screen.findByText('Введите название кампании.')).toBeVisible();
    await user.type(input('Название'), 'Гавань  ');
    await user.type(input('Тон'), campaign.tone);
    await user.type(input('Атмосфера'), campaign.worldLaws.atmosphere);
    await user.click(button('Добавить закон'));
    fireEvent.change(input('Закон 1'), { target: { value: 'Я'.repeat(201) } });
    await user.click(button('Создать кампанию'));
    expect(await screen.findByText('Не более 200 символов.')).toBeVisible();
    expect(request).toHaveBeenCalledTimes(1);
    await user.click(button('Добавить закон'));
    await user.type(input('Закон 2'), 'Прилив в полночь');
    await user.click(button('Удалить закон 1'));
    await user.click(button('Добавить табу'));
    await user.click(button('Удалить табу 1'));
    await user.click(button('Создать кампанию'));
    await screen.findByRole('heading', { name: campaign.title });
    expect(request).toHaveBeenNthCalledWith(
      2,
      '/api/v1/campaigns',
      expect.objectContaining({ method: 'POST' }),
    );
    expect(JSON.parse(String(request.mock.calls[1]?.[1]?.body))).toEqual({
      title: campaign.title,
      tone: campaign.tone,
      worldLaws: campaign.worldLaws,
    });
  });

  it('displays 400 errors at the title and the indexed world law', async () => {
    request
      .mockResolvedValueOnce(Response.json(campaign))
      .mockResolvedValueOnce(emptyLorePage())
      .mockResolvedValueOnce(emptyCharactersPage())
      .mockResolvedValueOnce(
        Response.json(
          { errors: { title: 'Укажите другое название', 'worldLaws.laws[0]': 'Проверьте закон' } },
          { status: 400 },
        ),
      );
    const user = openPage(path);
    await screen.findByDisplayValue(campaign.title);
    await user.click(button('Сохранить изменения'));
    await screen.findByText('Укажите другое название');
    expect(input('Название')).toHaveAccessibleDescription('Укажите другое название');
    expect(input('Закон 1')).toHaveAccessibleDescription('Проверьте закон');
  });

  it('keeps a conflicted draft until a successful explicit reload, then saves the loaded version', async () => {
    const latest = {
      ...campaign,
      title: 'Маяк',
      worldLaws: { ...campaign.worldLaws, laws: [], taboos: ['Огонь'] },
      version: 5,
    };
    request
      .mockResolvedValueOnce(Response.json(campaign))
      .mockResolvedValueOnce(emptyLorePage())
      .mockResolvedValueOnce(emptyCharactersPage())
      .mockResolvedValueOnce(Response.json({ currentVersion: 4 }, { status: 412 }))
      .mockResolvedValueOnce(new Response(null, { status: 500 }))
      .mockResolvedValueOnce(Response.json(latest))
      .mockResolvedValueOnce(Response.json({ ...latest, title: 'Маяк!', version: 6 }));
    const user = openPage(path);
    await screen.findByDisplayValue(campaign.title);
    await user.type(input('Название'), '!');
    await user.click(button('Сохранить изменения'));
    await screen.findByText('Запись изменена в другом окне');
    expect(button('Сохранить изменения')).toBeDisabled();
    expect(request).toHaveBeenCalledTimes(4);
    expect(JSON.parse(String(request.mock.calls[3]?.[1]?.body)).version).toBe(3);
    await user.click(button('Загрузить актуальную версию'));
    await screen.findByText(/Не удалось загрузить кампанию/);
    expect(input('Название')).toHaveValue('Гавань!');
    expect(button('Сохранить изменения')).toBeDisabled();
    await user.click(button('Загрузить актуальную версию'));
    await screen.findByDisplayValue('Маяк');
    expect(input('Табу 1')).toHaveValue('Огонь');
    expect(screen.queryByLabelText('Закон 1')).not.toBeInTheDocument();
    expect(screen.queryByText('Запись изменена в другом окне')).not.toBeInTheDocument();
    expect(request).toHaveBeenCalledTimes(6);
    await user.type(input('Название'), '!');
    await user.click(button('Сохранить изменения'));
    await screen.findByText('Изменения сохранены');
    expect(request).toHaveBeenNthCalledWith(
      7,
      `/api/v1${path}`,
      expect.objectContaining({ method: 'PUT' }),
    );
    expect(JSON.parse(String(request.mock.calls[6]?.[1]?.body))).toEqual({
      title: 'Маяк!',
      tone: latest.tone,
      worldLaws: latest.worldLaws,
      version: 5,
    });
  });

  it('paginates, opens a campaign and deletes only after confirmation', async () => {
    const confirm = vi
      .spyOn(window, 'confirm')
      .mockReturnValueOnce(false)
      .mockReturnValueOnce(true);
    request
      .mockResolvedValueOnce(
        Response.json({ items: [{ ...campaign, title: 'Арка' }], page: 0, size: 1, total: 2 }),
      )
      .mockResolvedValueOnce(Response.json({ items: [campaign], page: 1, size: 1, total: 2 }))
      .mockResolvedValueOnce(Response.json(campaign))
      .mockResolvedValueOnce(emptyLorePage())
      .mockResolvedValueOnce(emptyCharactersPage())
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
      .mockResolvedValueOnce(
        Response.json({ items: [{ ...campaign, title: 'Арка' }], page: 0, size: 1, total: 1 }),
      );
    const user = openPage('/campaigns');
    await user.click(await screen.findByRole('button', { name: 'Далее' }));
    await user.click(await screen.findByRole('link', { name: /Гавань/ }));
    await screen.findByDisplayValue(campaign.title);
    expect(screen.getByRole('link', { name: 'Все кампании' })).toHaveAttribute(
      'href',
      '/campaigns?page=1',
    );
    await user.click(button('Удалить кампанию'));
    expect(confirm).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledTimes(5);
    await user.click(button('Удалить кампанию'));
    await screen.findByText('Арка');
    expect(request).toHaveBeenNthCalledWith(
      6,
      `/api/v1${path}`,
      expect.objectContaining({ method: 'DELETE' }),
    );
  });

  it('shows a not-found state for a missing or unowned campaign', async () => {
    request.mockResolvedValueOnce(new Response(null, { status: 404 }));
    openPage(path);
    expect(await screen.findByRole('heading', { name: 'Кампания не найдена' })).toBeVisible();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });
});
