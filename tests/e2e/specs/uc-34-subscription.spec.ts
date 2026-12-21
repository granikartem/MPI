import { test, expect } from '../support/fixtures'
import { isoDatePlus, token } from '../support/api'
import { attemptLogin, createOrganization, loginAs, snapAt, uniqueOrgName } from './_uc25-34-helpers'

/**
 * UC-34 «Управлять подписками».
 * Суперпользователь в «Управлении» организацией меняет уровень, продлевает срок, блокирует
 * подписку (вход диспетчера отклоняется) и активирует её заново (вход возвращается).
 */
test('UC-34 · суперпользователь управляет подпиской организации', async ({ admin, ui }) => {
  const page = ui.page
  const suffix = token()
  const name = uniqueOrgName('UC-34')
  const dispatcherLogin = `uc34.${suffix}.disp`
  const dispatcherPassword = `Uc34-pass-${suffix}`
  const dispatcherName = `Диспетчер Подписки ${suffix}`
  const org = await createOrganization(admin, {
    name,
    tier: 'STANDARD',
    dispatcher: { fullName: dispatcherName, login: dispatcherLogin, password: dispatcherPassword },
  })

  await ui.loginSuperuser('/organizations')
  await expect(page.getByTestId('organizations-page')).toBeVisible()
  await expect(page.getByTestId(`organizations-row-${org.id}`)).toBeVisible()
  await expect(page.getByTestId(`organizations-row-${org.id}-tier`)).toHaveText('STANDARD')
  await expect(page.getByTestId(`organizations-row-${org.id}-subscription`)).toContainText('Активна')
  await snapAt(ui, `organizations-row-${org.id}-subscription`, 'Организация со STANDARD и активной подпиской')

  await page.getByTestId(`organizations-row-${org.id}-manage`).click()
  await expect(page.getByTestId(`organizations-row-${org.id}-admin`)).toBeVisible()
  await expect(page.getByTestId('org-admin-subscription-form')).toBeVisible()
  await expect(page.getByTestId('org-admin-subscription-status')).toContainText('Активна')
  await snapAt(ui, 'org-admin-subscription-form', 'Панель управления подпиской')

  // CHANGE_TIER: STANDARD → PRO.
  await page.getByTestId('org-admin-subscription-action').selectOption('CHANGE_TIER')
  await expect(page.getByTestId('org-admin-subscription-tier')).toBeVisible()
  await page.getByTestId('org-admin-subscription-tier').selectOption('PRO')
  await page.getByTestId('org-admin-subscription-submit').click()
  await expect(page.getByTestId(`organizations-row-${org.id}-tier`)).toHaveText('PRO')
  await snapAt(ui, `organizations-row-${org.id}-tier`, 'Уровень подписки изменён на PRO')

  // Повторная смена на тот же уровень отклоняется.
  await page.getByTestId('org-admin-subscription-action').selectOption('CHANGE_TIER')
  await page.getByTestId('org-admin-subscription-tier').selectOption('PRO')
  await page.getByTestId('org-admin-subscription-submit').click()
  await expect(page.getByTestId('org-admin-subscription-error')).toBeVisible()
  await expect(page.getByTestId('org-admin-subscription-error')).toContainText('уже выбран уровень PRO')
  await snapAt(ui, 'org-admin-subscription-error', 'Повторная смена на PRO отклонена')

  // RENEW: продление на 30 дней.
  const renewUntil = isoDatePlus(30)
  await page.getByTestId('org-admin-subscription-action').selectOption('RENEW')
  await expect(page.getByTestId('org-admin-subscription-period-end')).toBeVisible()
  await page.getByTestId('org-admin-subscription-period-end').fill(renewUntil)
  await page.getByTestId('org-admin-subscription-submit').click()
  await expect(page.getByTestId(`organizations-row-${org.id}-subscription`)).toContainText(renewUntil)
  await expect(page.getByTestId('org-admin-subscription-status')).toContainText(renewUntil)
  await snapAt(ui, `organizations-row-${org.id}-subscription`, `Подписка продлена до ${renewUntil}`)

  // BLOCK: блокировка закрывает доступ.
  await page.getByTestId('org-admin-subscription-action').selectOption('BLOCK')
  await page.getByTestId('org-admin-subscription-submit').click()
  await expect(page.getByTestId(`organizations-row-${org.id}-subscription`)).toContainText('Заблокирована')
  await snapAt(ui, `organizations-row-${org.id}-subscription`, 'Подписка заблокирована')

  // Заблокированный диспетчер не может войти.
  await ui.logout()
  await expect(page.getByTestId('login-page')).toBeVisible()
  expect(await attemptLogin(ui, dispatcherLogin, dispatcherPassword)).toBe(403)
  await expect(page.getByTestId('login-error')).toContainText('Подписка организации: заблокирована')
  await snapAt(ui, 'login-error', 'Вход диспетчера при заблокированной подписке отклонён')

  // ACTIVATE: активация с новым сроком возвращает доступ.
  await ui.loginSuperuser('/organizations')
  await expect(page.getByTestId('organizations-page')).toBeVisible()
  await expect(page.getByTestId(`organizations-row-${org.id}-subscription`)).toContainText('Заблокирована')
  await page.getByTestId(`organizations-row-${org.id}-manage`).click()
  await expect(page.getByTestId('org-admin-subscription-form')).toBeVisible()
  const activateUntil = isoDatePlus(45)
  await page.getByTestId('org-admin-subscription-action').selectOption('ACTIVATE')
  await page.getByTestId('org-admin-subscription-period-end').fill(activateUntil)
  await page.getByTestId('org-admin-subscription-submit').click()
  await expect(page.getByTestId(`organizations-row-${org.id}-subscription`)).toContainText('Активна')
  await expect(page.getByTestId(`organizations-row-${org.id}-subscription`)).toContainText(activateUntil)
  await snapAt(ui, `organizations-row-${org.id}-subscription`, 'Подписка активирована заново — доступ возвращён')

  // Доступ вернулся: диспетчер снова входит.
  await ui.logout()
  await loginAs(ui, dispatcherLogin, dispatcherPassword, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-name')).toContainText(dispatcherName)
  await snapAt(ui, 'user-bar-name', 'Диспетчер снова вошёл после активации подписки')
})
