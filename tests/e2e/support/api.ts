import { APIRequestContext, request as requestFactory } from '@playwright/test'
import { randomBytes } from 'node:crypto'

/**
 * Общие константы и REST-клиент Playwright-стенда.
 *
 * Сценарии сами готовят данные через публичный REST API (как это делает диспетчер/кладовщик
 * в реальной работе), а проверяемое действие выполняют через интерфейс.
 */

export const PASSWORD = process.env.E2E_PASSWORD ?? 'Passw0rd-e2e'
export const ADMIN_LOGIN = process.env.E2E_ADMIN_LOGIN ?? 'admin'
export const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD ?? 'admin'

export const DEFAULT_SEAL = 'SEAL-E2E-001'
export const TEMPLATE_PRIMM_NOVAC = 'bbbbbbbb-0000-0000-0000-000000000002'
export const TEMPLATE_GOODSPRINGS_NEW_VEGAS = 'bbbbbbbb-0000-0000-0000-000000000001'

/** Координаты контрольных точек маршрута (используются в полевых формах). */
export const PRIMM = { latitude: 35.61, longitude: -115.39 }
export const NOVAC = { latitude: 35.97, longitude: -115.07 }

export const FIELD_ROLES = ['DISPATCHER', 'WAREHOUSE_KEEPER', 'CARAVAN_MASTER', 'GUARD', 'MEDIC'] as const
export type FieldRole = (typeof FIELD_ROLES)[number]

export const ROLE_LABELS: Record<string, string> = {
  DISPATCHER: 'Диспетчер караванов',
  WAREHOUSE_KEEPER: 'Кладовщик',
  CARAVAN_MASTER: 'Караван-мастер',
  GUARD: 'Охранник',
  MEDIC: 'Полевой медик',
  SUPERUSER: 'Суперпользователь',
}

/** Базовый URL стенда (по умолчанию — Vite-клиент из docker compose). */
export function baseUrl(): string {
  return (process.env.E2E_BASE_URL ?? 'http://127.0.0.1:5173').replace(/\/+$/, '')
}

/** Короткий уникальный суффикс для имён организаций и логинов. */
export function token(): string {
  return randomBytes(4).toString('hex')
}

export function isoDatePlus(days: number): string {
  const d = new Date()
  d.setDate(d.getDate() + days)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

/** Учётные записи одной тестовой организации (созданы через REST суперпользователем). */
export interface TestOrg {
  id: string
  name: string
  tenantKey: string
  logins: Record<string, string>
  userIds: Record<string, string>
}

type Expected = number | number[]

/**
 * Тонкая обёртка над APIRequestContext: хранит cookie сессии, проверяет ожидаемый статус
 * и печатает понятную ошибку с телом ответа.
 */
export class Api {
  private constructor(
    readonly ctx: APIRequestContext,
    readonly base: string,
  ) {}

  static async open(base: string = baseUrl()): Promise<Api> {
    const ctx = await requestFactory.newContext({ baseURL: base, extraHTTPHeaders: { Accept: 'application/json' } })
    return new Api(ctx, base)
  }

  async login(login: string, password: string): Promise<this> {
    await this.post('/api/auth/login', { login, password })
    return this
  }

  async dispose(): Promise<void> {
    await this.ctx.dispose()
  }

  private async call(method: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE', path: string, data?: unknown, expected: Expected = 200): Promise<any> {
    const response = await this.ctx.fetch(path, {
      method,
      ...(data === undefined ? {} : { data }),
      headers: { Accept: 'application/json' },
    })
    const text = await response.text()
    let parsed: any = null
    if (text) {
      try {
        parsed = JSON.parse(text)
      } catch {
        parsed = text
      }
    }
    const allowed = Array.isArray(expected) ? expected : [expected]
    if (!allowed.includes(response.status())) {
      throw new Error(
        `${method} ${path}: ожидался HTTP ${allowed.join('/')}, получен ${response.status()}. Ответ: ${text.slice(0, 1500)}`,
      )
    }
    return parsed
  }

  get<T = any>(path: string, expected: Expected = 200): Promise<T> {
    return this.call('GET', path, undefined, expected)
  }

  post<T = any>(path: string, data?: unknown, expected: Expected = 200): Promise<T> {
    return this.call('POST', path, data, expected)
  }

  put<T = any>(path: string, data?: unknown, expected: Expected = 200): Promise<T> {
    return this.call('PUT', path, data, expected)
  }

  patch<T = any>(path: string, data?: unknown, expected: Expected = 200): Promise<T> {
    return this.call('PATCH', path, data, expected)
  }

  delete<T = any>(path: string, expected: Expected = 200): Promise<T> {
    return this.call('DELETE', path, undefined, expected)
  }
}

/** Создать отдельную организацию со всеми ролями (пароль у всех — PASSWORD). */
export async function createTestOrg(admin: Api, hint = 'playwright'): Promise<TestOrg> {
  const suffix = token()
  const name = `E2E · ${hint} · ${suffix}`.slice(0, 240)
  const logins: Record<string, string> = {
    DISPATCHER: `e2e.${suffix}.disp`,
    WAREHOUSE_KEEPER: `e2e.${suffix}.wh`,
    CARAVAN_MASTER: `e2e.${suffix}.master`,
    GUARD: `e2e.${suffix}.guard`,
    MEDIC: `e2e.${suffix}.medic`,
    GUARD_2: `e2e.${suffix}.guard2`,
  }
  const created = await admin.post('/api/organizations', {
    name,
    subscriptionTier: 'STANDARD',
    legalAddress: 'E2E stand, Mojave',
    primaryContact: 'E2E Dispatcher',
    contactChannel: 'e2e@karavany.test',
    region: 'Mojave',
    firstDispatcher: {
      fullName: 'Диспетчер E2E',
      login: logins.DISPATCHER,
      initialPassword: PASSWORD,
      contactChannel: 'e2e@karavany.test',
    },
  }, 201)

  const userIds: Record<string, string> = { DISPATCHER: created.firstDispatcher.id }
  const fullNames: Record<string, string> = {
    WAREHOUSE_KEEPER: 'Кладовщик E2E',
    CARAVAN_MASTER: 'Караван-мастер E2E',
    GUARD: 'Охранник E2E',
    MEDIC: 'Полевой медик E2E',
    GUARD_2: 'Охранник E2E второй',
  }
  for (const role of ['WAREHOUSE_KEEPER', 'CARAVAN_MASTER', 'GUARD', 'MEDIC', 'GUARD_2']) {
    const user = await admin.post('/api/users', {
      organizationId: created.id,
      fullName: fullNames[role],
      role: role === 'GUARD_2' ? 'GUARD' : role,
      login: logins[role],
      initialPassword: PASSWORD,
      contactChannel: 'e2e@karavany.test',
    }, 201)
    userIds[role] = user.id
  }

  return { id: created.id, name, tenantKey: created.tenantKey, logins, userIds }
}

/** Понятное имя теста для организации: «UC-1 · …» → «UC-1». */
export function orgHintFromTitle(title: string): string {
  const m = title.match(/UC-\d+[^·:—]*/i)
  return (m ? m[0] : title).trim().slice(0, 80)
}
