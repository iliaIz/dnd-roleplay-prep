import { expect, test } from '@playwright/test';

test('full stage 2 scenario: campaign, lore search, character and cheat sheet on the dev stack', async ({
  page,
  context,
}) => {
  const suffix = Date.now();
  const username = `stage2_${suffix}`;
  const displayName = 'Мастер Этапа 2';
  const campaignTitle = `Гавань ${suffix}`;
  const loreTitle = `Маяк-${suffix}`;
  const loreContent = 'Старый маяк светит даже в самый густой туман.';
  const tag = 'гавань';

  const apiResponses: Array<{ method: string; url: string; status: number }> = [];
  const mutatingRequests: Array<{ method: string; url: string; xsrf: string | undefined }> = [];
  let recording = false;

  page.on('request', (request) => {
    if (!recording) return;
    const method = request.method().toUpperCase();
    const url = request.url();
    if (!url.includes('/api/v1/')) return;
    if (method === 'GET' || method === 'HEAD' || method === 'OPTIONS') return;
    mutatingRequests.push({ method, url, xsrf: request.headers()['x-xsrf-token'] });
  });
  page.on('response', (response) => {
    if (!recording) return;
    const url = response.url();
    if (!url.includes('/api/v1/')) return;
    apiResponses.push({
      method: response.request().method().toUpperCase(),
      url,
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
    await expect(page.getByRole('link', { name: /Шпаргалка перед игрой/ })).toHaveAttribute(
      'href',
      '/campaigns',
    );
    const cookies = await context.cookies();
    expect(cookies.find((cookie) => cookie.name === 'DNDPREP_SESSION')?.httpOnly).toBe(true);
    expect(cookies.find((cookie) => cookie.name === 'XSRF-TOKEN')).toBeDefined();
    recording = true;
  });

  await test.step('create a campaign with world laws', async () => {
    await page.getByRole('link', { name: /Кампании/ }).click();
    await page.getByRole('button', { name: 'Создать кампанию' }).click();
    await page.getByRole('textbox', { name: 'Название', exact: true }).fill(campaignTitle);
    await page.getByRole('textbox', { name: 'Тон', exact: true }).fill('Мрачная сказка');
    await page.getByRole('textbox', { name: 'Атмосфера', exact: true }).fill('Туман над гаванью');
    await page.getByRole('button', { name: 'Добавить закон' }).click();
    await page.getByRole('textbox', { name: 'Закон 1' }).fill('Прилив в полночь');
    await page.getByRole('button', { name: 'Добавить табу' }).click();
    await page.getByRole('textbox', { name: 'Табу 1' }).fill('Не называть истинное имя');
    await page.getByRole('button', { name: 'Создать кампанию' }).click();
    await expect(page).toHaveURL(/\/campaigns\/[0-9a-f-]+$/);
    await expect(page.getByRole('heading', { name: campaignTitle })).toBeVisible();
    await expect(page.getByRole('textbox', { name: 'Название', exact: true })).toHaveValue(
      campaignTitle,
    );
  });

  await test.step('add a pinned lore entry and find it through the search UI', async () => {
    const loreRegion = page.getByRole('region', { name: 'Лор кампании' });
    await loreRegion.getByRole('button', { name: 'Добавить запись' }).click();
    await loreRegion.getByLabel('Тип записи').selectOption('LOCATION');
    await loreRegion.getByRole('textbox', { name: 'Название записи' }).fill(loreTitle);
    await loreRegion.getByRole('textbox', { name: 'Содержание' }).fill(loreContent);
    await loreRegion.getByRole('textbox', { name: 'Теги' }).fill(tag);
    await loreRegion.getByRole('button', { name: 'Добавить тег' }).click();
    await loreRegion.getByRole('checkbox', { name: 'Закрепить запись' }).check();
    await loreRegion.getByRole('button', { name: 'Создать запись' }).click();
    await expect(loreRegion.getByRole('heading', { name: loreTitle })).toBeVisible();

    const searchRegion = page.getByRole('region', { name: 'Поиск по лору' });
    await searchRegion.getByRole('searchbox', { name: 'Поисковый запрос' }).fill(loreTitle);
    await searchRegion.getByRole('button', { name: 'Найти' }).click();
    await expect(searchRegion.getByText('Найдено записей: 1')).toBeVisible();
    const result = searchRegion.getByRole('article').filter({ hasText: loreTitle });
    await expect(result).toBeVisible();
    await expect(result).toContainText('Локация');
    await expect(result).toContainText('#гавань');
    await expect(result).toContainText('Закреплено');
    await expect(result).toContainText('FTS');
  });

  let characterEditorUrl = '';
  await test.step('create a character with all three blocks filled in', async () => {
    await page.getByRole('button', { name: 'Создать персонажа' }).click();
    await expect(page).toHaveURL(/\/characters\/[0-9a-f-]+\?campaignId=[0-9a-f-]+$/);
    await expect(page.getByRole('heading', { name: 'Новый персонаж' })).toBeVisible();

    await page.getByRole('textbox', { name: 'Имя персонажа' }).fill('Мара Ветрова');
    await page.getByRole('textbox', { name: 'Архетип' }).fill('Наёмница с принципами');
    await page.getByRole('textbox', { name: 'Цель' }).fill('Защитить гавань от тумана');
    await page.getByRole('textbox', { name: 'Рана' }).fill('Предательство друга');

    await page.getByRole('button', { name: 'Добавить принцип' }).click();
    await page.getByRole('textbox', { name: 'Принцип 1' }).fill('Не бросаю своих');
    await page.getByRole('button', { name: 'Добавить страх' }).click();
    await page.getByRole('textbox', { name: 'Страх 1' }).fill('Остаться в одиночестве');
    await page.getByRole('button', { name: 'Добавить антипаттерн' }).click();
    await page.getByRole('textbox', { name: 'Антипаттерн 1' }).fill('Беру всё под контроль');

    await page
      .getByRole('textbox', { name: 'Темп и манера речи' })
      .fill('Говорит неспешно, низким голосом');
    await page.getByRole('button', { name: 'Добавить фразу' }).click();
    await page.getByRole('textbox', { name: 'Фраза 1' }).fill('Спокойно, только спокойно');
    await page.getByRole('button', { name: 'Добавить речевой тик' }).click();
    await page.getByRole('textbox', { name: 'Речевой тик 1' }).fill('Хм-м…');
    await page.getByRole('button', { name: 'Добавить привычку' }).click();
    await page.getByRole('textbox', { name: 'Привычка 1' }).fill('Потирает подбородок');

    await page
      .getByRole('textbox', { name: 'Эмоциональный тон' })
      .fill('Настороженно, но с надеждой');
    await page.getByRole('button', { name: 'Добавить крючок' }).click();
    await page.getByRole('textbox', { name: 'Крючок 1' }).fill('Долг перед гильдией');

    await page.getByRole('button', { name: 'Сохранить персонажа' }).click();
    await expect(page.getByText('Изменения сохранены')).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Мара Ветрова' })).toBeVisible();
    characterEditorUrl = page.url();
  });

  await test.step('open the cheat sheet and see anchors, pinned lore and empty challenges', async () => {
    await page.getByRole('link', { name: 'Шпаргалка', exact: true }).click();
    await expect(page).toHaveURL(/\/characters\/[0-9a-f-]+\/cheat-sheet\?campaignId=[0-9a-f-]+$/);
    await expect(page.getByRole('heading', { name: 'Шпаргалка: Мара Ветрова' })).toBeVisible();

    const core = page.getByRole('region', { name: 'Ядро личности' });
    await expect(core).toContainText('Защитить гавань от тумана');
    await expect(core).toContainText('Предательство друга');
    await expect(core).toContainText('Не бросаю своих');
    await expect(core).toContainText('Остаться в одиночестве');
    await expect(core).toContainText('Беру всё под контроль');

    const voice = page.getByRole('region', { name: 'Голос персонажа' });
    await expect(voice).toContainText('Говорит неспешно, низким голосом');
    await expect(voice).toContainText('Спокойно, только спокойно');
    await expect(voice).toContainText('Хм-м…');
    await expect(voice).toContainText('Потирает подбородок');

    const session = page.getByRole('region', { name: 'Состояние сессии' });
    await expect(session).toContainText('Настороженно, но с надеждой');
    await expect(session).toContainText('Долг перед гильдией');

    const campaign = page.getByRole('region', { name: 'Сводка кампании' });
    await expect(campaign).toContainText(campaignTitle);
    await expect(campaign).toContainText('Мрачная сказка');
    await expect(campaign).toContainText('Прилив в полночь');
    await expect(campaign).toContainText('Не называть истинное имя');
    await expect(campaign).toContainText('Туман над гаванью');

    const lore = page.getByRole('region', { name: 'Закреплённый лор' });
    await expect(lore.getByRole('heading', { name: loreTitle })).toBeVisible();
    await expect(lore).toContainText('Локация');
    await expect(lore).toContainText('Закреплено');
    await expect(lore).toContainText('#гавань');
    await expect(lore).toContainText(loreContent);

    const challenges = page.getByRole('region', { name: 'Задачки на отыгрыш' });
    await expect(challenges).toContainText('Активных задачек пока нет');
    await expect(challenges.getByRole('link', { name: 'Перейти к подготовке' })).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/prep\?campaignId=[0-9a-f-]+$/,
    );

    await expect(page.getByRole('link', { name: 'Подготовка к игре' })).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/prep\?campaignId=[0-9a-f-]+$/,
    );
    const editLink = page.getByRole('link', { name: 'Редактировать персонажа' });
    await expect(editLink).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\?campaignId=[0-9a-f-]+$/,
    );
    await expect(page.getByRole('link', { name: 'К кампании' })).toBeVisible();
  });

  await test.step('home links all prep modes to the last character without any "Скоро" badge', async () => {
    await page.getByRole('link', { name: 'Tabletop Prep' }).click();
    await expect(
      page.getByRole('heading', { name: `С возвращением, ${displayName}` }),
    ).toBeVisible();
    const cheatSheetCard = page.getByRole('link', { name: /Шпаргалка перед игрой/ });
    await expect(cheatSheetCard).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/cheat-sheet\?campaignId=[0-9a-f-]+$/,
    );
    await expect(page.getByText('Скоро')).toHaveCount(0);
    const voiceCard = page
      .locator('li')
      .filter({ has: page.getByRole('heading', { name: 'Этюд / Дилемма' }) });
    await expect(voiceCard).not.toContainText('Скоро');
    await expect(voiceCard).toContainText('Открыть голосовую сцену');
    await expect(voiceCard.getByRole('link')).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/voice\?campaignId=[0-9a-f-]+$/,
    );
    for (const title of ['Блиц-настройка', 'Задачки на отыгрыш']) {
      const card = page.locator('li').filter({ has: page.getByRole('heading', { name: title }) });
      await expect(card).not.toContainText('Скоро');
      await expect(card).toContainText('Открыть подготовку');
      await expect(card.getByRole('link')).toHaveAttribute(
        'href',
        /\/characters\/[0-9a-f-]+\/prep\?campaignId=[0-9a-f-]+$/,
      );
    }
    const prepHref = await page
      .locator('li')
      .filter({ has: page.getByRole('heading', { name: 'Блиц-настройка' }) })
      .getByRole('link')
      .getAttribute('href');
    expect(prepHref).toBeTruthy();
    await cheatSheetCard.click();
    await expect(page.getByRole('heading', { name: 'Шпаргалка: Мара Ветрова' })).toBeVisible();

    await page.goto(characterEditorUrl);
    await expect(page.getByRole('textbox', { name: 'Имя персонажа' })).toHaveValue('Мара Ветрова');
    await page.getByRole('link', { name: 'Tabletop Prep' }).click();
    await expect(page.getByRole('link', { name: /Шпаргалка перед игрой/ })).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/cheat-sheet\?campaignId=[0-9a-f-]+$/,
    );
    await expect(
      page
        .locator('li')
        .filter({ has: page.getByRole('heading', { name: 'Блиц-настройка' }) })
        .getByRole('link'),
    ).toHaveAttribute('href', prepHref ?? '');
  });

  await test.step('all API mutations carried X-XSRF-TOKEN and no request was rejected', async () => {
    // Wait for any trailing response handlers.
    await expect
      .poll(() => mutatingRequests.filter((entry) => entry.method === 'POST').length)
      .toBeGreaterThanOrEqual(3);
    expect(mutatingRequests.some((entry) => entry.method === 'PUT')).toBe(true);
    for (const entry of mutatingRequests) {
      expect(entry.xsrf, `${entry.method} ${entry.url} should carry X-XSRF-TOKEN`).toBeTruthy();
    }
    const rejected = apiResponses.filter(
      (entry) => entry.status === 401 || entry.status === 403 || entry.status === 412,
    );
    expect(rejected, JSON.stringify(rejected)).toEqual([]);
    const failed = apiResponses.filter((entry) => entry.status >= 400);
    expect(failed, JSON.stringify(failed)).toEqual([]);
    expect(
      apiResponses.some(
        (entry) =>
          entry.method === 'GET' &&
          /\/cheat-sheet$/.test(new URL(entry.url).pathname) &&
          entry.status === 200,
      ),
    ).toBe(true);
  });
});
