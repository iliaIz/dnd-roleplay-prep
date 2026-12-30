import { expect, test } from '@playwright/test';

test('full stage 4 scenario: voice card is active on home and the voice page degrades honestly without Gemini key', async ({
  page,
  context,
}) => {
  const suffix = Date.now();
  const username = `stage4_${suffix}`;
  const displayName = 'Мастер Этапа 4';
  const campaignTitle = `Гавань этапа 4 ${suffix}`;
  const characterName = 'Мара Ветрова';

  const voiceRequests: Array<{ method: string; url: string; status: number }> = [];
  const voiceSockets: string[] = [];
  let recording = false;

  page.on('websocket', (socket) => {
    if (recording) voiceSockets.push(socket.url());
  });
  page.on('response', (response) => {
    if (!recording) return;
    const url = new URL(response.url());
    if (!url.pathname.endsWith('/prep-sessions/live-scene/voice')) return;
    voiceRequests.push({
      method: response.request().method().toUpperCase(),
      url: response.url(),
      status: response.status(),
    });
  });

  await test.step('dev-login via the UI', async () => {
    await page.goto('/');
    await expect(page).toHaveURL(/\/login$/);
    await page.getByLabel(/Идентификатор профиля/).fill(username);
    await page.getByLabel('Отображаемое имя').fill(displayName);
    await page.getByRole('button', { name: 'Войти в dev-сессию' }).click();
    await expect(
      page.getByRole('heading', { name: `С возвращением, ${displayName}` }),
    ).toBeVisible();
    const cookies = await context.cookies();
    expect(cookies.find((cookie) => cookie.name === 'DNDPREP_SESSION')?.httpOnly).toBe(true);
    expect(cookies.find((cookie) => cookie.name === 'XSRF-TOKEN')).toBeDefined();
    recording = true;
  });

  await test.step('the voice card is active on home and has no "Скоро" badge', async () => {
    await expect(page.getByText('Скоро')).toHaveCount(0);
    await expect(page.getByText(/Голосовые режимы появятся/)).toHaveCount(0);
    const voiceCard = page
      .locator('li')
      .filter({ has: page.getByRole('heading', { name: 'Этюд / Дилемма' }) });
    await expect(voiceCard).toBeVisible();
    await expect(voiceCard).not.toContainText('Скоро');
    await expect(voiceCard.getByRole('link')).toHaveAttribute('href', '/campaigns');
  });

  let voicePath = '';
  await test.step('create a campaign and character so home links the voice card to the voice page', async () => {
    await page.getByRole('link', { name: /Кампании/ }).click();
    await page.getByRole('button', { name: 'Создать кампанию' }).click();
    await page.getByRole('textbox', { name: 'Название', exact: true }).fill(campaignTitle);
    await page.getByRole('button', { name: 'Создать кампанию' }).click();
    await expect(page).toHaveURL(/\/campaigns\/[0-9a-f-]+$/);
    await expect(page.getByRole('heading', { name: campaignTitle })).toBeVisible();

    await page.getByRole('button', { name: 'Создать персонажа' }).click();
    await expect(page).toHaveURL(/\/characters\/[0-9a-f-]+\?campaignId=[0-9a-f-]+$/);
    await page.getByRole('textbox', { name: 'Имя персонажа' }).fill(characterName);
    await page.getByRole('button', { name: 'Сохранить персонажа' }).click();
    await expect(page.getByText('Изменения сохранены')).toBeVisible();
    await expect(page.getByRole('heading', { name: characterName })).toBeVisible();

    const voiceCardLink = page.getByRole('link', { name: 'Этюд / Дилемма' });
    await expect(voiceCardLink).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/voice\?campaignId=[0-9a-f-]+$/,
    );
    voicePath = `${new URL(page.url()).pathname}/voice`;

    await page.getByRole('link', { name: 'Tabletop Prep' }).click();
    await expect(
      page.getByRole('heading', { name: `С возвращением, ${displayName}` }),
    ).toBeVisible();
    await expect(page.getByText('Скоро')).toHaveCount(0);
    const homeVoiceCard = page
      .locator('li')
      .filter({ has: page.getByRole('heading', { name: 'Этюд / Дилемма' }) });
    await expect(homeVoiceCard).toContainText('Открыть голосовую сцену');
    await expect(homeVoiceCard).not.toContainText('Скоро');
    await expect(homeVoiceCard.getByRole('link')).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/voice\?campaignId=[0-9a-f-]+$/,
    );
    await homeVoiceCard.getByRole('link').click();
    await expect(page).toHaveURL(/\/characters\/[0-9a-f-]+\/voice\?campaignId=[0-9a-f-]+$/);
    expect(new URL(page.url()).pathname).toBe(voicePath);
  });

  await test.step('the voice page explains 503 without a Gemini key and does not start a scene', async () => {
    await expect(
      page.getByRole('heading', { name: `Голосовая сцена: ${characterName}` }),
    ).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Этюд / Дилемма' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Начать сцену' })).toBeVisible();

    const createResponse = page.waitForResponse((response) => {
      const url = new URL(response.url());
      return (
        response.request().method() === 'POST' &&
        url.pathname.endsWith('/prep-sessions/live-scene/voice')
      );
    });
    await page.getByRole('button', { name: 'Начать сцену' }).click();
    expect((await createResponse).status()).toBe(503);

    await expect(page.getByRole('alert')).toContainText(
      'Голосовая сцена недоступна: не настроен ключ Gemini',
    );
    await expect(page.getByRole('button', { name: 'Повторить запуск' })).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Этюд / Дилемма' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Завершить сцену' })).toHaveCount(0);
    await expect(page.getByRole('region', { name: 'Субтитры сцены' })).toHaveCount(0);
    expect(voiceSockets.some((url) => url.includes('/ws/voice/'))).toBe(false);
    expect(voiceRequests).toHaveLength(1);
    expect(voiceRequests[0]?.status).toBe(503);
  });
});
