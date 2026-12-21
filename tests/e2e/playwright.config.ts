import { defineConfig } from '@playwright/test'

/**
 * Playwright UI-сценарии ИС «Караваны».
 *
 * Два проекта (TestPlan 8.1, 5.2.4):
 *  - desktop — стационарный терминал диспетчера, 1024×768, мышь;
 *  - mobile  — полевой Pip-Boy, 512×256, сенсорный ввод, DPR 1 (эмуляция Chrome DevTools).
 *
 * Один и тот же сценарий запускается в обоих проектах: так проверяется, что прецедент
 * выполняется и на ПК, и на мобильном (полевом) интерфейсе.
 */
const baseURL = (process.env.E2E_BASE_URL ?? 'http://127.0.0.1:5173').replace(/\/+$/, '')

export default defineConfig({
  testDir: './specs',
  outputDir: './artifacts/test-results',
  globalSetup: './support/global-setup.ts',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: 0,
  workers: Number(process.env.E2E_WORKERS ?? 2),
  timeout: 120_000,
  expect: { timeout: 15_000 },
  reporter: [
    ['list'],
    ['html', { outputFolder: 'playwright-report', open: 'never' }],
    ['json', { outputFile: 'artifacts/results.json' }],
  ],
  use: {
    baseURL,
    locale: 'ru-RU',
    timezoneId: 'Europe/Moscow',
    actionTimeout: 20_000,
    navigationTimeout: 30_000,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    video: 'off',
  },
  projects: [
    {
      name: 'desktop',
      use: {
        browserName: 'chromium',
        viewport: { width: 1024, height: 768 },
      },
    },
    {
      name: 'mobile',
      // Полевой Pip-Boy: TestPlan 8.1, п. 2 — 512×256, DPR 1, сенсорный ввод.
      use: {
        browserName: 'chromium',
        viewport: { width: 512, height: 256 },
        screen: { width: 512, height: 256 },
        isMobile: true,
        hasTouch: true,
        deviceScaleFactor: 1,
      },
    },
  ],
})
