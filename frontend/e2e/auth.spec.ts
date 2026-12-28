import { expect, test } from '@playwright/test';

test.describe('Dev session authentication', () => {
  test('guards the app, signs in with a dev profile, keeps the session and logs out', async ({
    page,
    context,
  }) => {
    const username = `e2e_${Date.now()}`;
    const displayName = 'E2E Master';

    await page.goto('/');
    await expect(page).toHaveURL(/\/login$/);
    await expect(page.getByRole('heading', { name: 'Вход в мастерскую отыгрыша' })).toBeVisible();

    await page.getByLabel(/Идентификатор профиля/i).fill(username);
    await page.getByLabel('Отображаемое имя').fill(displayName);
    await page.getByRole('button', { name: 'Войти в dev-сессию' }).click();

    await expect(page).toHaveURL(/\/$/);
    await expect(
      page.getByRole('heading', { name: `С возвращением, ${displayName}` }),
    ).toBeVisible();

    const sessionCookie = (await context.cookies()).find(
      (cookie) => cookie.name === 'DNDPREP_SESSION',
    );
    expect(sessionCookie).toBeDefined();
    expect(sessionCookie?.httpOnly).toBe(true);
    expect(sessionCookie?.sameSite).toBe('Lax');

    await page.reload();
    await expect(
      page.getByRole('heading', { name: `С возвращением, ${displayName}` }),
    ).toBeVisible();

    await page.getByRole('button', { name: 'Выйти' }).click();
    await expect(page).toHaveURL(/\/login$/);

    await page.goto('/');
    await expect(page).toHaveURL(/\/login$/);

    const meResponse = await page.request.get('/api/v1/auth/me');
    expect(meResponse.status()).toBe(401);
  });

  test('shows OAuth2 failure banner from the redirect query', async ({ page }) => {
    await page.goto('/login?error=oauth2');
    await expect(page.getByRole('alert')).toContainText('Не удалось завершить вход через OAuth2');
  });

  test('renders a not-found page for unknown routes', async ({ page }) => {
    await page.goto('/login');
    await page.goto('/unknown-route');
    await expect(page.getByRole('heading', { name: 'Страница не найдена' })).toBeVisible();
  });
});
