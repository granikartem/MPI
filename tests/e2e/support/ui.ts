import { expect, Page, TestInfo } from '@playwright/test'
import fs from 'node:fs'
import path from 'node:path'
import { ADMIN_LOGIN, ADMIN_PASSWORD, PASSWORD, TestOrg } from './api'

/** Каталог пошаговых снимков «как пользоваться UI» (открывается без Playwright). */
export function walkthroughRoot(): string {
  return path.resolve(process.cwd(), process.env.E2E_WALKTHROUGH_DIR ?? 'walkthrough')
}

function slugify(value: string): string {
  return value
    .toLowerCase()
    .replace(/[^a-z0-9а-яё]+/gi, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 80)
}

/**
 * Обёртка над страницей: вход через форму, переходы по карточке рейса и пошаговые снимки.
 * Каждый снимок попадает и в HTML-отчёт Playwright, и в каталог walkthrough (его можно
 * просто открыть в файловом менеджере и листать шаги сценария).
 */
export class Ui {
  private shots = 0

  constructor(
    readonly page: Page,
    readonly info: TestInfo,
  ) {}

  get project(): string {
    return this.info.project.name
  }

  /** Имя каталога сценария: «uc-01-…» (включает файл и название теста, чтобы не было коллизий). */
  private scenarioDir(): string {
    const file = path.basename(this.info.file, '.spec.ts')
    const title = slugify(this.info.title).slice(0, 64)
    return path.join(walkthroughRoot(), this.project, `${file}__${title}`)
  }

  /** Сохранить кадр текущего экрана в HTML-отчёт и в walkthrough. Возвращает путь к файлу. */
  async snap(title: string): Promise<string> {
    const index = String(++this.shots).padStart(2, '0')
    const name = `${index}-${slugify(title) || 'step'}.png`
    const dir = this.scenarioDir()
    fs.mkdirSync(dir, { recursive: true })
    const file = path.join(dir, name)
    await this.page.screenshot({ path: file, fullPage: false })
    await this.info.attach(`${index} · ${title}`, { path: file, contentType: 'image/png' })
    return file
  }

  /** Открыть путь приложения (без входа). */
  async goto(route: string): Promise<void> {
    await this.page.goto(route)
  }

  /** Войти через экран входа /login (после входа остаёмся на указанном пути). */
  async login(org: TestOrg, role: string, route = '/requests'): Promise<void> {
    await this.page.goto(route)
    await expect(this.page.getByTestId('login-page')).toBeVisible()
    await this.page.getByTestId('login-username').fill(org.logins[role])
    await this.page.getByTestId('login-password').fill(PASSWORD)
    await this.page.getByTestId('login-submit').click()
    await expect(this.page.getByTestId('login-page')).toHaveCount(0)
    await expect(this.page.getByTestId('login-error')).toHaveCount(0)
  }

  /** Войти суперпользователем (admin / admin) на указанный экран. */
  async loginSuperuser(route = '/organizations'): Promise<void> {
    await this.page.goto(route)
    await expect(this.page.getByTestId('login-page')).toBeVisible()
    await this.page.getByTestId('login-username').fill(ADMIN_LOGIN)
    await this.page.getByTestId('login-password').fill(ADMIN_PASSWORD)
    await this.page.getByTestId('login-submit').click()
    await expect(this.page.getByTestId('login-page')).toHaveCount(0)
  }

  /** Выйти из сессии через кнопку «выход» в шапке (доступна на всех экранах, кроме стартовой). */
  async logout(): Promise<void> {
    await this.page.getByTestId('user-bar-logout').click()
    await expect(this.page.getByTestId('login-page')).toBeVisible()
  }

  /** Сменить роль: выйти и войти другим пользователем, оставаясь на том же пути. */
  async switchRole(org: TestOrg, role: string, route = '/requests'): Promise<void> {
    if (await this.page.getByTestId('login-page').count() === 0) {
      if (await this.page.getByTestId('user-bar-logout').count() === 0) {
        // Стартовая страница не содержит панель пользователя — уходим на терминал.
        await this.page.goto('/requests')
      }
      await this.logout()
    }
    await this.login(org, role, route)
  }

  /** Дождаться загрузки реестра рейсов (любое из состояний: строки, пусто или ошибка). */
  async waitRegistryLoaded(): Promise<void> {
    const registry = this.page.getByTestId('registry')
    await expect(registry).toBeVisible()
    await expect(
      this.page
        .getByTestId('registry-meta')
        .or(this.page.getByTestId('registry-empty-organization'))
        .or(this.page.getByTestId('registry-error-state'))
        .first(),
    ).toBeVisible()
  }

  /** Открыть карточку рейса кнопкой «Карточка рейса» в реестре. */
  async openTrip(requestId: string): Promise<void> {
    await this.page.getByTestId(`registry-open-${requestId}`).click()
    await expect(this.page.getByTestId('trip-detail')).toBeVisible()
    await expect(this.page.getByTestId('trip-status')).toBeVisible()
  }

  /** Дождаться перезагрузки документов карточки после сохранения. */
  async waitTripLoaded(): Promise<void> {
    await expect(this.page.getByTestId('trip-status')).toBeVisible()
    await expect(this.page.getByTestId('trip-loading')).toHaveCount(0)
  }

  async closeTripCard(): Promise<void> {
    await this.page.getByTestId('trip-close').click()
    await expect(this.page.getByTestId('trip-detail')).toHaveCount(0)
  }

  /** Открыть окно статуса кликом по бейджу статуса в строке реестра. */
  async openStatusModal(requestId: string): Promise<void> {
    await this.page.getByTestId(`registry-status-badge-${requestId}`).click()
    await expect(this.page.getByTestId('status-modal')).toBeVisible()
  }

  /** Открыть разбор risk_score кликом по бейджу риска в строке реестра. */
  async openRiskModal(requestId: string): Promise<void> {
    await this.page.getByTestId(`registry-risk-badge-${requestId}`).click()
    await expect(this.page.getByTestId('risk-modal')).toBeVisible()
  }
}
