import { test, expect } from '../support/fixtures'
import { ADMIN_LOGIN, ADMIN_PASSWORD, FIELD_ROLES, PASSWORD } from '../support/api'
import { snapAt } from './_uc25-34-helpers'

/**
 * UC-25 «Аутентификация».
 * Основной поток: вход по логину/паролю, сохранение сессии после F5, выход и повторный запрет
 * доступа к /requests без сессии. Дополнительно — вход со страницы /login открывает интерфейс
 * роли: диспетчер → /requests, суперпользователь → /organizations (UC-25, шаг 5).
 */
test('UC-25 · вход, сохранение сессии и выход', async ({ org, ui }) => {
  const page = ui.page
  const login = org.logins.DISPATCHER

  // 1. Без сессии прямой заход на /requests открывает экран входа.
  await ui.goto('/requests')
  await expect(page.getByTestId('login-page')).toBeVisible()
  await expect(page.getByTestId('console-page')).toHaveCount(0)
  await ui.snap('Экран входа без сессии')

  // 2. Неверный пароль: остаёмся на форме, ошибка, введённый логин сохранён.
  await page.getByTestId('login-username').fill(login)
  await page.getByTestId('login-password').fill('wrong-pass-000')
  await page.getByTestId('login-submit').click()
  await expect(page.getByTestId('login-error')).toBeVisible()
  await expect(page.getByTestId('login-error')).toContainText('Неверный логин или пароль')
  await expect(page.getByTestId('login-username')).toHaveValue(login)
  await expect(page.getByTestId('login-page')).toBeVisible()
  await snapAt(ui, 'login-error', 'Неверный пароль — ошибка, логин сохранён')

  // 3. Верный пароль → терминал диспетчера.
  await page.getByTestId('login-password').fill(PASSWORD)
  await page.getByTestId('login-submit').click()
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('login-page')).toHaveCount(0)
  await expect(page.getByTestId('user-bar-name')).toContainText('Диспетчер')
  await snapAt(ui, 'user-bar-name', 'Вход выполнен — терминал диспетчера')

  // 4. F5: сессия сохраняется.
  await page.reload()
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('login-page')).toHaveCount(0)
  await snapAt(ui, 'user-bar-name', 'Сессия пережила перезагрузку страницы')

  // 5. Выход: снова экран входа; прямой заход на /requests требует аутентификации.
  await ui.logout()
  await expect(page.getByTestId('user-bar')).toHaveCount(0)
  await ui.snap('После выхода — экран входа')
  await page.goto('/requests')
  await expect(page.getByTestId('login-page')).toBeVisible()
  await expect(page.getByTestId('console-page')).toHaveCount(0)
  await ui.snap('После выхода /requests снова требует вход')
})

test('UC-25 · вход со страницы /login открывает интерфейс роли', async ({ org, ui }) => {
  const page = ui.page

  await ui.goto('/login')
  await expect(page.getByTestId('login-page')).toBeVisible()
  await ui.snap('Форма входа по адресу /login')

  await page.getByTestId('login-username').fill(org.logins.DISPATCHER)
  await page.getByTestId('login-password').fill(PASSWORD)
  await page.getByTestId('login-submit').click()

  // Вход с /login открывает терминал роли, а не стартовую страницу с кнопками обеих консолей.
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('landing-page')).toHaveCount(0)
  await expect(page.getByTestId('login-page')).toHaveCount(0)
  await expect(page).toHaveURL(/\/requests$/)
  await snapAt(ui, 'user-bar-name', 'После входа с /login — терминал диспетчера')

  // Суперпользователь с того же адреса /login попадает в консоль организаций.
  await ui.logout()
  await ui.goto('/login')
  await expect(page.getByTestId('login-page')).toBeVisible()
  await page.getByTestId('login-username').fill(ADMIN_LOGIN)
  await page.getByTestId('login-password').fill(ADMIN_PASSWORD)
  await page.getByTestId('login-submit').click()

  await expect(page.getByTestId('organizations-page')).toBeVisible()
  await expect(page.getByTestId('landing-page')).toHaveCount(0)
  await expect(page).toHaveURL(/\/organizations$/)
  await snapAt(ui, 'organizations-health', 'После входа суперпользователя с /login — консоль организаций')
})

/**
 * Стартовая страница с выбором «терминал диспетчера / консоль организаций» — только для
 * суперпользователя. Обычные роли (диспетчер, караван-мастер, кладовщик, охранник, медик)
 * после входа с `/` сразу попадают в свой терминал рейсов, Landing им не показывается.
 */
test('UC-25 · стартовая с выбором — только у суперпользователя, остальные роли сразу в терминале', async ({ org, ui }) => {
  const page = ui.page

  for (const role of FIELD_ROLES) {
    await ui.goto('/')
    await expect(page.getByTestId('login-page')).toBeVisible()
    await page.getByTestId('login-username').fill(org.logins[role])
    await page.getByTestId('login-password').fill(PASSWORD)
    await page.getByTestId('login-submit').click()

    // Никакого выбора: роль сразу открывает /requests, Landing в DOM отсутствует.
    await expect(page.getByTestId('console-page')).toBeVisible()
    await expect(page.getByTestId('landing-page')).toHaveCount(0)
    await expect(page).toHaveURL(/\/requests$/)
    await expect(page.getByTestId('console-nav-home')).toHaveCount(0)
    await ui.logout()
  }

  // Суперпользователю выбор доступен: Landing → консоль организаций / терминал диспетчера.
  await ui.loginSuperuser('/')
  await expect(page.getByTestId('landing-page')).toBeVisible()
  await expect(page.getByTestId('landing-open-organizations')).toBeVisible()
  await expect(page.getByTestId('landing-open-requests')).toBeVisible()
  await snapAt(ui, 'landing-page', 'Стартовая с выбором — только у суперпользователя')
  await page.getByTestId('landing-open-organizations').click()
  await expect(page.getByTestId('organizations-page')).toBeVisible()
  await expect(page).toHaveURL(/\/organizations$/)
  await page.goto('/')
  await expect(page.getByTestId('landing-page')).toBeVisible()
  await page.getByTestId('landing-open-requests').click()
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page).toHaveURL(/\/requests$/)
  await expect(page.getByTestId('console-nav-home')).toBeVisible()
})

/**
 * Регрессия: сессия может истечь/быть инвалидирована, пока вкладка открыта. Тогда рабочий запрос
 * получает 401 «Требуется вход в систему». Страница не должна оставаться в «полу-живом» виде:
 * старая шапка + ошибка реестра. Ожидаем экран входа с объяснением и нормальный повторный вход.
 * Заодно проверяем, что у диспетчера в шапке — имя организации, а не «Рейсы · организация».
 */
test('UC-25 · истёкшая сессия: 401 сбрасывает устаревшую шапку и возвращает на вход', async ({ org, ui }) => {
  const page = ui.page

  await ui.login(org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId('console-org-title')).toContainText(org.name)

  await page.context().clearCookies()
  await page.getByTestId('registry-reload').click()

  await expect(page.getByTestId('login-page')).toBeVisible()
  await expect(page.getByTestId('login-session-expired')).toContainText('Сессия истекла')
  await expect(page.getByTestId('user-bar')).toHaveCount(0)
  await expect(page.getByTestId('console-page')).toHaveCount(0)
  await ui.snap('Сессия истекла — экран входа с пояснением')

  await page.getByTestId('login-username').fill(org.logins.DISPATCHER)
  await page.getByTestId('login-password').fill(PASSWORD)
  await page.getByTestId('login-submit').click()
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('console-org-title')).toContainText(org.name)
})
