import { test, expect } from '../support/fixtures'
import { token } from '../support/api'
import { createOrganization, loginAs, snapAt, uniqueLogin, uniqueOrgName } from './_uc25-34-helpers'

/**
 * UC-32 «Создать организацию».
 * Суперпользователь заполняет мастер из двух шагов (реквизиты + первый диспетчер) и создаёт
 * организацию; она появляется в реестре, а первый диспетчер может войти.
 */
test('UC-32 · суперпользователь создаёт организацию с первым диспетчером', async ({ admin, ui }) => {
  const page = ui.page
  const suffix = token()
  const name = uniqueOrgName('UC-32')
  const dispatcherLogin = `uc32.${suffix}.disp`
  const dispatcherPassword = `Uc32-pass-${suffix}`
  const dispatcherName = `Диспетчер Первый ${suffix}`

  await ui.loginSuperuser('/organizations')
  await expect(page.getByTestId('organizations-page')).toBeVisible()
  await expect(page.getByTestId('organizations-form')).toBeVisible()
  await expect(page.getByTestId('organizations-registry')).toBeVisible()
  await ui.snap('Консоль организаций: форма создания')

  // STEP 1: перезаписываем предзаполненные примеры собственными реквизитами.
  await page.getByTestId('organizations-form-name').fill(name)
  await page.getByTestId('organizations-form-tier-PRO').click()
  await page.getByTestId('organizations-form-legal-address').fill('Freeside, North Gate, Block 4 / NCR')
  await page.getByTestId('organizations-form-primary-contact').fill(`E2E Contact ${suffix}`)
  await page.getByTestId('organizations-form-contact-channel').fill(`uc32.${suffix}@karavany.test`)
  await page.getByTestId('organizations-form-region').fill('Mojave · NV')

  // STEP 2: первый диспетчер.
  await page.getByTestId('organizations-form-dispatcher-name').fill(dispatcherName)
  await page.getByTestId('organizations-form-dispatcher-login').fill(dispatcherLogin)
  await page.getByTestId('organizations-form-dispatcher-password').fill(dispatcherPassword)
  await page.getByTestId('organizations-form-dispatcher-contact').fill(`disp.${suffix}@karavany.test`)
  await expect(page.getByTestId('organizations-form-tier-PRO')).toHaveAttribute('aria-pressed', 'true')
  await ui.snap('Мастер заполнен: PRO, реквизиты и первый диспетчер')

  await page.getByTestId('organizations-form-submit').click()
  await expect(page.getByTestId('organizations-form-success')).toBeVisible()
  await expect(page.getByTestId('organizations-form-success')).toContainText(name)
  await snapAt(ui, 'organizations-form-success', 'Организация создана — сообщение об успехе')

  const organizations = await admin.get('/api/organizations')
  const created = organizations.find((o: any) => o.name === name)
  if (!created) throw new Error(`Организация ${name} не найдена через API после создания`)
  expect(created.subscriptionTier).toBe('PRO')
  expect(created.userCount).toBe(1)
  expect(created.hasDispatcher).toBe(true)

  // Первый диспетчер создан с ролью DISPATCHER и выданным логином.
  const users = await admin.get(`/api/users?organizationId=${created.id}`)
  expect(users).toHaveLength(1)
  expect(users[0].login).toBe(dispatcherLogin)
  expect(users[0].role).toBe('DISPATCHER')

  await expect(page.getByTestId(`organizations-row-${created.id}`)).toBeVisible()
  await expect(page.getByTestId(`organizations-row-${created.id}-name`)).toHaveText(name)
  await expect(page.getByTestId(`organizations-row-${created.id}-tier`)).toHaveText('PRO')
  await expect(page.getByTestId(`organizations-row-${created.id}-users`)).toHaveText('1')
  await expect(page.getByTestId(`organizations-row-${created.id}-subscription`)).toContainText('Активна')
  await snapAt(ui, `organizations-row-${created.id}-name`, 'Строка новой организации в реестре')

  // Первый диспетчер может войти выданными данными.
  await ui.logout()
  await loginAs(ui, dispatcherLogin, dispatcherPassword, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-name')).toContainText(dispatcherName)
  await snapAt(ui, 'user-bar-name', 'Первый диспетчер новой организации вошёл в систему')
})

test('UC-32 · занятое название организации отклоняется', async ({ admin, ui }) => {
  const page = ui.page
  const suffix = token()
  const existingName = uniqueOrgName('UC-32 busy')
  const existing = await createOrganization(admin, { name: existingName, tier: 'BASIC' })
  const dispatcherLogin = uniqueLogin('uc32.busy')
  const dispatcherPassword = `Uc32-busy-${suffix}`

  await ui.loginSuperuser('/organizations')
  await expect(page.getByTestId('organizations-page')).toBeVisible()
  await expect(page.getByTestId(`organizations-row-${existing.id}-name`)).toHaveText(existingName)
  await snapAt(ui, `organizations-row-${existing.id}-name`, 'Реестр организаций перед проверкой дубликата')

  // Пустое название — кнопка создания доступна, но нативная валидация не даёт отправить форму,
  // фокусирует поле и показывает сообщение (UI-99).
  await page.getByTestId('organizations-form-name').fill('')
  await expect(page.getByTestId('organizations-form-submit')).toBeEnabled()
  await page.getByTestId('organizations-form-submit').click()
  await expect(page.getByTestId('organizations-form-name')).toBeFocused()
  const nameValidity = await page
    .getByTestId('organizations-form-name')
    .evaluate((element) => ({ valid: (element as HTMLInputElement).validity.valid, message: (element as HTMLInputElement).validationMessage }))
  expect(nameValidity.valid).toBe(false)
  expect(nameValidity.message).toBeTruthy()
  await snapAt(ui, 'organizations-form-submit', 'Пустое название — нативная валидация, фокус на поле')

  await page.getByTestId('organizations-form-name').fill(existingName)
  await page.getByTestId('organizations-form-dispatcher-name').fill('Дубликат Организации')
  await page.getByTestId('organizations-form-dispatcher-login').fill(dispatcherLogin)
  await page.getByTestId('organizations-form-dispatcher-password').fill(dispatcherPassword)
  await page.getByTestId('organizations-form-dispatcher-contact').fill('busy@karavany.test')
  await page.getByTestId('organizations-form-submit').click()

  await expect(page.getByTestId('organizations-form-error')).toBeVisible()
  await expect(page.getByTestId('organizations-form-error')).toContainText('уже существует')
  await expect(page.getByTestId('organizations-form-success')).toHaveCount(0)
  await snapAt(ui, 'organizations-form-error', 'Занятое название — ошибка формы, организация не создана')

  // Вторая организация с тем же названием не появилась.
  const organizations = await admin.get('/api/organizations')
  expect(
    organizations.filter((o: any) => String(o.name).toLowerCase() === existingName.toLowerCase()),
  ).toHaveLength(1)
})
