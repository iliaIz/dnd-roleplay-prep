import fs from 'node:fs';
import { type ConsoleMessage, chromium, type Page, type Response } from '@playwright/test';

const LOGIN_HEADING = 'Вход в мастерскую отыгрыша';
const READY_TIMEOUT_MS = 10_000;
const TOTAL_TIMEOUT_MS = 180_000;

function describeError(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

export default async function globalSetup(): Promise<void> {
  const baseURL = process.env.E2E_BASE_URL ?? 'http://127.0.0.1:5173';
  const browser = await chromium.launch();
  const page: Page = await browser.newPage();
  const consoleErrors: string[] = [];
  const badResponses: string[] = [];

  page.on('console', (message: ConsoleMessage) => {
    if (message.type() === 'error') {
      consoleErrors.push(message.text());
    }
  });
  page.on('pageerror', (error: Error) => {
    consoleErrors.push(`pageerror: ${error.message}`);
  });
  page.on('response', (response: Response) => {
    if (response.status() >= 400) {
      badResponses.push(`${response.status()} ${response.url()}`);
    }
  });

  const deadline = Date.now() + TOTAL_TIMEOUT_MS;
  let attempts = 0;
  let lastError: unknown;

  try {
    while (Date.now() < deadline) {
      attempts += 1;
      consoleErrors.length = 0;
      badResponses.length = 0;
      const startedAt = Date.now();
      try {
        await page.goto(`${baseURL}/login`, { waitUntil: 'domcontentloaded', timeout: 30_000 });
        await page
          .getByRole('heading', { name: LOGIN_HEADING })
          .waitFor({ state: 'visible', timeout: READY_TIMEOUT_MS });
        console.log(
          `Login page rendered after ${attempts} attempt(s), ${Date.now() - startedAt}ms`,
        );
        return;
      } catch (error) {
        lastError = error;
        console.log(
          `Attempt ${attempts} failed after ${Date.now() - startedAt}ms: ${describeError(error).split('\n')[0]}; bad responses: ${
            [...new Set(badResponses)].slice(0, 5).join(', ') || 'none'
          }; console errors: ${consoleErrors.slice(0, 3).join(' | ') || 'none'}`,
        );
        await new Promise((resolve) => setTimeout(resolve, 1_000));
      }
    }

    const failureDir = 'test-results';
    fs.mkdirSync(failureDir, { recursive: true });
    await page
      .screenshot({ path: `${failureDir}/global-setup-failure.png`, fullPage: true })
      .catch(() => {});
    const bodyText = await page
      .locator('body')
      .textContent()
      .catch(() => '');
    const html = await page.content().catch(() => '');
    fs.writeFileSync(
      `${failureDir}/global-setup-failure.txt`,
      [
        `url: ${page.url()}`,
        `title: ${await page.title().catch(() => '')}`,
        `bad responses:\n${badResponses.join('\n')}`,
        `console errors:\n${consoleErrors.join('\n')}`,
        `body:\n${bodyText.slice(0, 2000)}`,
        `html length: ${html.length}`,
      ].join('\n'),
    );
    throw lastError;
  } finally {
    await browser.close();
  }
}
