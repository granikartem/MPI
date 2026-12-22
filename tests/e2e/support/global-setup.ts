import { ADMIN_LOGIN, ADMIN_PASSWORD, baseUrl } from './api'

/**
 * Перед прогоном убеждаемся, что стенд поднят и доступен суперпользователь.
 * Если нет — падаем сразу с инструкцией, а не 68 непонятными таймаутами.
 */
export default async function globalSetup(): Promise<void> {
  const base = baseUrl()
  const hint =
    `Playwright-стенд недоступен по адресу ${base}.\n` +
    'Поднимите тестовый контур из корня репозитория: docker compose up -d --build\n' +
    'и дождитесь ответа http://127.0.0.1:8080/api/health со статусом "ok".\n' +
    'Другой адрес клиента задаётся переменной E2E_BASE_URL.'

  let health: Response
  try {
    health = await fetch(`${base}/api/health`)
  } catch (cause) {
    throw new Error(`${hint}\nПричина: ${(cause as Error).message}`)
  }
  if (!health.ok) {
    throw new Error(`${hint}\nGET /api/health вернул HTTP ${health.status}.`)
  }
  const body = (await health.json()) as { status?: string; postgres?: string; mongo?: string }
  if (body.status !== 'ok' || body.postgres !== 'up' || body.mongo !== 'up') {
    throw new Error(`${hint}\nСостояние зависимостей: ${JSON.stringify(body)}`)
  }

  // Мок внешних сервисов могли изменить вручную через пульт (/__mock): сбрасываем
  // к дефолтам, иначе risk_score и рекомендации в сценариях будут плавать.
  // Если мока рядом нет (другой контур) — не падаем, просто предупреждаем.
  const mockBase = process.env.E2E_MOCK_URL ?? 'http://127.0.0.1:8089'
  try {
    const reset = await fetch(`${mockBase}/__mock/reset`, { method: 'POST' })
    if (!reset.ok) console.warn(`[global-setup] POST ${mockBase}/__mock/reset → HTTP ${reset.status}`)
  } catch (cause) {
    console.warn(`[global-setup] Мок ${mockBase} недоступен, состояние не сброшено: ${(cause as Error).message}`)
  }

  let login: Response
  try {
    login = await fetch(`${base}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ login: ADMIN_LOGIN, password: ADMIN_PASSWORD }),
    })
  } catch (cause) {
    throw new Error(`${hint}\nНе удалось войти суперпользователем: ${(cause as Error).message}`)
  }
  if (!login.ok) {
    throw new Error(
      `Не удалось войти суперпользователем ${ADMIN_LOGIN} (HTTP ${login.status}). ` +
        'Проверьте E2E_ADMIN_LOGIN / E2E_ADMIN_PASSWORD. На чистом стенде это admin / admin.',
    )
  }
}
