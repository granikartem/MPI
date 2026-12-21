import { test as base, expect } from '@playwright/test'
import { ADMIN_LOGIN, ADMIN_PASSWORD, Api, TestOrg, createTestOrg, orgHintFromTitle } from './api'
import { Seed } from './seed'
import { Ui } from './ui'

/**
 * Фикстуры Playwright-сценариев:
 *  - admin — сессия суперпользователя (одна на worker);
 *  - org   — свежая организация с сотрудниками всех ролей (своя на каждый тест);
 *  - seed  — помощники подготовки данных через REST;
 *  - ui    — вход через форму, открытие карточки и пошаговые снимки.
 */
type WorkerFixtures = {
  admin: Api
}

type TestFixtures = {
  org: TestOrg
  seed: Seed
  ui: Ui
}

export const test = base.extend<TestFixtures, WorkerFixtures>({
  admin: [
    async ({}, use) => {
      const api = await Api.open()
      await api.login(ADMIN_LOGIN, ADMIN_PASSWORD)
      await use(api)
      await api.dispose()
    },
    { scope: 'worker' },
  ],

  org: async ({ admin }, use, testInfo) => {
    const org = await createTestOrg(admin, orgHintFromTitle(testInfo.title))
    await use(org)
  },

  seed: async ({ admin, org }, use) => {
    const seed = new Seed(admin, org)
    try {
      await use(seed)
    } finally {
      await seed.dispose()
    }
  },

  ui: async ({ page }, use, testInfo) => {
    await use(new Ui(page, testInfo))
  },
})

export { expect }
