import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';

function seedActiveChallenge(characterId: string, title: string, triggerCue: string) {
  const repoRoot = path.resolve(fileURLToPath(new URL('.', import.meta.url)), '..', '..');
  const defaultProject = path
    .basename(repoRoot)
    .toLowerCase()
    .replace(/[^a-z0-9_-]/g, '');
  const project =
    process.env.E2E_COMPOSE_PROJECT ?? process.env.COMPOSE_PROJECT_NAME ?? defaultProject;
  const dbUser = process.env.POSTGRES_USER ?? 'dnd_prep';
  const dbName = process.env.POSTGRES_DB ?? 'dnd_prep';
  const quoteSql = (value: string) => value.replace(/'/g, "''");
  const sql = `INSERT INTO prep.roleplay_challenges (id, character_id, title, trigger_cue, status)
    VALUES ('${randomUUID()}', '${characterId}', '${quoteSql(title)}', '${quoteSql(triggerCue)}', 'ACTIVE')`;
  execFileSync(
    'docker',
    [
      'compose',
      '-f',
      path.join(repoRoot, 'compose.dev.yaml'),
      '-p',
      project,
      'exec',
      '-T',
      'postgres',
      'psql',
      '-v',
      'ON_ERROR_STOP=1',
      '-U',
      dbUser,
      '-d',
      dbName,
      '-c',
      sql,
    ],
    { stdio: 'pipe' },
  );
}

test('full stage 3 scenario: prep modes degrade honestly without Gemini, manual transcript persists and cheat sheet shows active challenges', async ({
  page,
  context,
}) => {
  const suffix = Date.now();
  const username = `stage3_${suffix}`;
  const displayName = 'Мастер Этапа 3';
  const campaignTitle = `Гавань этапа 3 ${suffix}`;
  const loreTitle = `Маяк-3-${suffix}`;
  const loreContent = 'Старый маяк светит даже в самый густой туман.';
  const characterName = 'Мара Ветрова';
  const challengeTitle = `Сдержать слово ${suffix}`;
  const challengeCue = 'Когда давят на страх.';
  const transcript = [
    'Игрок: Я не отдам тебе карту.',
    'Директор: Тогда говори с клинком.',
    'Игрок: Ладно, забирай.',
  ].join('\n');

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
    await expect(page.getByText('Этап 3 (Текстовые режимы и разбор сцены)')).toBeVisible();
    const cookies = await context.cookies();
    expect(cookies.find((cookie) => cookie.name === 'DNDPREP_SESSION')?.httpOnly).toBe(true);
    expect(cookies.find((cookie) => cookie.name === 'XSRF-TOKEN')).toBeDefined();
    recording = true;
  });

  let characterId = '';
  await test.step('create a campaign with pinned lore and a character', async () => {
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

    const loreRegion = page.getByRole('region', { name: 'Лор кампании' });
    await loreRegion.getByRole('button', { name: 'Добавить запись' }).click();
    await loreRegion.getByLabel('Тип записи').selectOption('LOCATION');
    await loreRegion.getByRole('textbox', { name: 'Название записи' }).fill(loreTitle);
    await loreRegion.getByRole('textbox', { name: 'Содержание' }).fill(loreContent);
    await loreRegion.getByRole('textbox', { name: 'Теги' }).fill('гавань');
    await loreRegion.getByRole('button', { name: 'Добавить тег' }).click();
    await loreRegion.getByRole('checkbox', { name: 'Закрепить запись' }).check();
    await loreRegion.getByRole('button', { name: 'Создать запись' }).click();
    await expect(loreRegion.getByRole('heading', { name: loreTitle })).toBeVisible();

    await page.getByRole('button', { name: 'Создать персонажа' }).click();
    await expect(page).toHaveURL(/\/characters\/[0-9a-f-]+\?campaignId=[0-9a-f-]+$/);
    await page.getByRole('textbox', { name: 'Имя персонажа' }).fill(characterName);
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
    await expect(page.getByRole('heading', { name: characterName })).toBeVisible();
    characterId = new URL(page.url()).pathname.split('/').pop() ?? '';
    expect(characterId).toMatch(/^[0-9a-f-]+$/);
  });

  await test.step('open prep from the character page and seed an active challenge', async () => {
    seedActiveChallenge(characterId, challengeTitle, challengeCue);
    await page.getByRole('link', { name: 'Подготовка к игре' }).click();
    await expect(page).toHaveURL(/\/characters\/[0-9a-f-]+\/prep\?campaignId=[0-9a-f-]+$/);
    await expect(page.getByRole('heading', { name: `Подготовка: ${characterName}` })).toBeVisible();
    await expect(page.getByRole('region', { name: 'Блиц-настройка' })).toBeVisible();
    await expect(page.getByRole('region', { name: 'Задачки на отыгрыш' })).toBeVisible();
    await expect(page.getByRole('region', { name: 'Разбор транскрипта' })).toBeVisible();
  });

  await test.step('blitz start explains missing Gemini key and does not create a session', async () => {
    const blitz = page.getByRole('region', { name: 'Блиц-настройка' });
    await blitz.getByRole('button', { name: 'Начать блиц' }).click();
    await expect(blitz.getByRole('alert')).toContainText(
      'ИИ сейчас недоступен: не настроен ключ Gemini',
    );
    await expect(blitz.getByRole('button', { name: 'Повторить' })).toBeVisible();
    await expect(blitz.getByRole('textbox', { name: 'Ответ персонажа' })).toHaveCount(0);
  });

  await test.step('challenges list seeded data, update statuses and explain 503 on generation', async () => {
    const challenges = page.getByRole('region', { name: 'Задачки на отыгрыш' });
    const statusSelect = challenges.getByRole('combobox', {
      name: `Статус задачки «${challengeTitle}»`,
    });
    await expect(challenges.getByRole('heading', { name: challengeTitle })).toBeVisible();
    await expect(challenges).toContainText(challengeCue);
    await expect(statusSelect).toHaveValue('ACTIVE');

    const waitForStatusUpdate = () =>
      page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          response.request().method() === 'PUT' &&
          /\/api\/v1\/campaigns\/[^/]+\/characters\/[^/]+\/challenges\/[0-9a-f-]+$/.test(
            url.pathname,
          ) &&
          response.status() === 200
        );
      });

    await Promise.all([waitForStatusUpdate(), statusSelect.selectOption('COMPLETED')]);
    await expect(statusSelect).toHaveValue('COMPLETED');
    await expect(
      challenges.locator('article span').filter({ hasText: /^Выполнена$/ }),
    ).toBeVisible();

    await Promise.all([waitForStatusUpdate(), statusSelect.selectOption('SKIPPED')]);
    await expect(statusSelect).toHaveValue('SKIPPED');
    await expect(
      challenges.locator('article span').filter({ hasText: /^Пропущена$/ }),
    ).toBeVisible();

    await Promise.all([waitForStatusUpdate(), statusSelect.selectOption('ACTIVE')]);
    await expect(statusSelect).toHaveValue('ACTIVE');
    await expect(challenges.locator('article span').filter({ hasText: /^Активна$/ })).toBeVisible();

    await challenges.getByRole('button', { name: 'Сгенерировать задачки' }).click();
    await expect(challenges.getByRole('alert')).toContainText(
      'ИИ сейчас недоступен: не настроен ключ Gemini',
    );
    await expect(challenges.getByRole('button', { name: 'Повторить' })).toBeVisible();
  });

  await test.step('manual transcript saves, persists after reload and analyze explains 503 without leaving ACTIVE', async () => {
    const transcriptRegion = page.getByRole('region', { name: 'Разбор транскрипта' });
    const textarea = transcriptRegion.getByRole('textbox', { name: 'Транскрипт сцены' });
    await textarea.fill(transcript);
    await transcriptRegion.getByRole('button', { name: 'Сохранить транскрипт' }).click();
    await expect(transcriptRegion.getByText('Транскрипт сохранён')).toBeVisible();
    await expect(transcriptRegion.getByText('Статус: Активна')).toBeVisible();

    await transcriptRegion.getByRole('button', { name: 'Запустить разбор' }).click();
    await expect(transcriptRegion.getByRole('alert')).toContainText(
      'ИИ сейчас недоступен: не настроен ключ Gemini',
    );
    await expect(transcriptRegion.getByText('Статус: Активна')).toBeVisible();
    await expect(transcriptRegion.getByRole('button', { name: 'Запустить разбор' })).toBeVisible();

    await page.reload();
    await expect(page.getByRole('heading', { name: `Подготовка: ${characterName}` })).toBeVisible();
    const reloadedTranscript = page.getByRole('region', { name: 'Разбор транскрипта' });
    await expect(reloadedTranscript.getByRole('textbox', { name: 'Транскрипт сцены' })).toHaveValue(
      transcript,
    );
    await expect(reloadedTranscript.getByText('Статус: Активна')).toBeVisible();
  });

  await test.step('cheat sheet shows the active challenge and links back to prep', async () => {
    await page.getByRole('link', { name: 'Шпаргалка', exact: true }).click();
    await expect(page).toHaveURL(/\/characters\/[0-9a-f-]+\/cheat-sheet\?campaignId=[0-9a-f-]+$/);
    await expect(page.getByRole('heading', { name: `Шпаргалка: ${characterName}` })).toBeVisible();
    const challenges = page.getByRole('region', { name: 'Задачки на отыгрыш' });
    await expect(challenges.getByRole('heading', { name: challengeTitle })).toBeVisible();
    await expect(challenges).toContainText(challengeCue);
    await expect(challenges.getByText('Активна', { exact: true })).toBeVisible();
    await expect(challenges).not.toContainText('Активных задачек пока нет');
    await expect(page.getByRole('link', { name: 'Подготовка к игре' })).toHaveAttribute(
      'href',
      /\/characters\/[0-9a-f-]+\/prep\?campaignId=[0-9a-f-]+$/,
    );
    await page.getByRole('link', { name: 'Подготовка к игре' }).click();
    await expect(page.getByRole('heading', { name: `Подготовка: ${characterName}` })).toBeVisible();
  });

  await test.step('all API mutations carried X-XSRF-TOKEN, only AI endpoints returned expected 503', async () => {
    await expect
      .poll(() => mutatingRequests.filter((entry) => entry.method === 'POST').length)
      .toBeGreaterThanOrEqual(4);
    expect(mutatingRequests.some((entry) => entry.method === 'PUT')).toBe(true);
    for (const entry of mutatingRequests) {
      expect(entry.xsrf, `${entry.method} ${entry.url} should carry X-XSRF-TOKEN`).toBeTruthy();
    }
    const rejected = apiResponses.filter(
      (entry) => entry.status === 401 || entry.status === 403 || entry.status === 412,
    );
    expect(rejected, JSON.stringify(rejected)).toEqual([]);
    const failed = apiResponses.filter((entry) => entry.status >= 400);
    expect(failed.length, JSON.stringify(failed)).toBeGreaterThanOrEqual(3);
    for (const entry of failed) {
      expect(entry.status, JSON.stringify(entry)).toBe(503);
      expect(new URL(entry.url).pathname).toMatch(
        /\/(prep-sessions\/blitz|challenges\/generate|prep-sessions\/[0-9a-f-]+\/analyze)$/,
      );
    }
    const failedPaths = failed.map((entry) => new URL(entry.url).pathname);
    expect(failedPaths.some((entry) => entry.endsWith('/prep-sessions/blitz'))).toBe(true);
    expect(failedPaths.some((entry) => entry.endsWith('/challenges/generate'))).toBe(true);
    expect(failedPaths.some((entry) => /\/prep-sessions\/[0-9a-f-]+\/analyze$/.test(entry))).toBe(
      true,
    );
  });
});
