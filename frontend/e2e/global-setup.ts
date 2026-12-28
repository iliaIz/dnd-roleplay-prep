import { chromium } from '@playwright/test';

const LOGIN_HEADING = 'Вход в мастерскую отыгрыша';

/**
 * On a cold dependency cache the Vite dev server answers the first page load with
 * "504 Outdated Optimize Dep" while it re-bundles dependencies, and the automatic
 * reload can be missed by a browser that connects after the optimizer finishes.
 * Reload until the SPA actually renders so tests never race the cold cache.
 */
export default async function globalSetup(): Promise<void> {
  const baseURL = process.env.E2E_BASE_URL ?? 'http://127.0.0.1:5173';
  const browser = await chromium.launch();
  const page = await browser.newPage();
  const deadline = Date.now() + 60_000;
  try {
    for (;;) {
      await page.goto(`${baseURL}/login`, { waitUntil: 'domcontentloaded' });
      try {
        await page
          .getByRole('heading', { name: LOGIN_HEADING })
          .waitFor({ state: 'visible', timeout: 5_000 });
        return;
      } catch (error) {
        if (Date.now() >= deadline) {
          throw error;
        }
      }
    }
  } finally {
    await browser.close();
  }
}
