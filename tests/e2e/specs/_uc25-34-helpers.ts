import { expect } from '../support/fixtures'
import { Api, token } from '../support/api'
import { Ui } from '../support/ui'

/**
 * Вспомогательные шаги для сценариев UC-25…UC-34.
 * Действия пользователя выполняются через data-testid; API используется только для подготовки
 * данных и для получения id, по которому строится data-testid строки таблицы.
 */

/** Вход через форму входа произвольным логином (например, только что созданным). */
export async function loginAs(ui: Ui, login: string, password: string, route = '/requests'): Promise<void> {
  await ui.page.goto(route)
  await expect(ui.page.getByTestId('login-page')).toBeVisible()
  await ui.page.getByTestId('login-username').fill(login)
  await ui.page.getByTestId('login-password').fill(password)
  await ui.page.getByTestId('login-submit').click()
  await expect(ui.page.getByTestId('login-page')).toHaveCount(0)
  await expect(ui.page.getByTestId('login-error')).toHaveCount(0)
}

/**
 * Попытка входа с уже открытой формы входа, которая должна быть отклонена.
 * Возвращает HTTP-статус ответа /api/auth/login (401 — неверные данные, 403 — доступ запрещён).
 */
export async function attemptLogin(ui: Ui, login: string, password: string): Promise<number> {
  const page = ui.page
  await page.getByTestId('login-username').fill(login)
  await page.getByTestId('login-password').fill(password)
  const responsePromise = page.waitForResponse(
    (r) => r.url().includes('/api/auth/login') && r.request().method() === 'POST',
  )
  await page.getByTestId('login-submit').click()
  const response = await responsePromise
  await expect(page.getByTestId('login-error')).toBeVisible()
  await expect(page.getByTestId('login-page')).toBeVisible()
  return response.status()
}

/**
 * Прокрутить элемент (по data-testid) в зону видимости и сделать пошаговый снимок.
 * Нужно для Pip-Boy 512×256: иначе в кадр не попадёт строка таблицы или сообщение об ошибке.
 */
export async function snapAt(ui: Ui, testId: string, title: string): Promise<string> {
  await ui.page.getByTestId(testId).scrollIntoViewIfNeeded()
  return ui.snap(title)
}

/** id пользователя организации через API — чтобы адресовать строку по data-testid. */
export async function userByLogin(admin: Api, organizationId: string, login: string): Promise<any> {
  const users = await admin.get(`/api/users?organizationId=${organizationId}`)
  const found = users.find((u: any) => u.login === login)
  expect(found, `В организации ${organizationId} нет пользователя ${login}`).toBeTruthy()
  return found
}

/** Уникальное имя организации для суперпользовательских сценариев. */
export function uniqueOrgName(hint: string): string {
  return `E2E · ${hint} · ${token()}`
}

/** Уникальный логин (логины глобально уникальны на стенде). */
export function uniqueLogin(prefix: string): string {
  return `${prefix}.${token()}`
}

/** Создать организацию через REST суперпользователя (подготовка данных для UC-32…UC-34). */
export async function createOrganization(
  admin: Api,
  opts: {
    name: string
    tier?: string
    dispatcher?: { fullName: string; login: string; password: string }
  },
): Promise<{ id: string; name: string; tenantKey: string }> {
  const body: Record<string, unknown> = {
    name: opts.name,
    subscriptionTier: opts.tier ?? 'STANDARD',
    legalAddress: 'E2E stand, Mojave',
    primaryContact: 'E2E Contact',
    contactChannel: 'e2e@karavany.test',
    region: 'Mojave',
  }
  if (opts.dispatcher) {
    body.firstDispatcher = {
      fullName: opts.dispatcher.fullName,
      login: opts.dispatcher.login,
      initialPassword: opts.dispatcher.password,
      contactChannel: 'e2e@karavany.test',
    }
  }
  const created = await admin.post('/api/organizations', body, 201)
  return { id: created.id, name: created.name, tenantKey: created.tenantKey }
}
