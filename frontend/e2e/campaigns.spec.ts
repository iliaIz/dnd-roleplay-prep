import { expect, test } from '@playwright/test';

test('a stale campaign draft is replaced only after an explicit reload', async ({
  page,
  context,
}) => {
  await page.goto('/campaigns');
  await expect(page).toHaveURL(/\/login$/);
  await page.getByLabel(/Идентификатор профиля/).fill(`campaign_${Date.now()}`);
  await page.getByRole('button', { name: 'Войти в dev-сессию' }).click();
  await page.getByRole('link', { name: /Кампании/ }).click();
  await page.getByRole('button', { name: 'Создать кампанию' }).click();
  const title = page.getByRole('textbox', { name: 'Название', exact: true });
  await title.fill('Гавань');
  await page.getByRole('button', { name: 'Создать кампанию' }).click();
  const save = page.getByRole('button', { name: 'Сохранить изменения' });
  await expect(save).toBeVisible();
  await title.fill('Черновик');

  const other = await context.newPage();
  await other.goto(page.url());
  await other.getByRole('textbox', { name: 'Название', exact: true }).fill('Маяк');
  await other.getByRole('button', { name: 'Сохранить изменения' }).click();
  await expect(other.getByText('Изменения сохранены')).toBeVisible();

  await save.click();
  await expect(page.getByText('Запись изменена в другом окне')).toBeVisible();
  await expect(save).toBeDisabled();
  await expect(title).toHaveValue('Черновик');
  await page.getByRole('button', { name: 'Загрузить актуальную версию' }).click();
  await expect(title).toHaveValue('Маяк');
  await title.fill('Старый маяк');
  await save.click();
  await expect(page.getByText('Изменения сохранены')).toBeVisible();
});
