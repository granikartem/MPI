import { chromium, request } from '@playwright/test'

const base = 'http://127.0.0.1:5173'
const api = await request.newContext({ baseURL: base })
await api.post('/api/auth/login', { data: { login: 'admin', password: 'admin' } })
const ts = Date.now().toString(36)
const orgName = `MapPreview ${ts}`
const login = `mapprev.${ts}`
const r = await api.post('/api/organizations', { data: {
  name: orgName, subscriptionTier: 'STANDARD', firstDispatcher: {
    fullName: 'Диспетчер MapPreview', login, initialPassword: 'Passw0rd-e2e', contactChannel: 'tg' } } })
if (!r.ok()) { console.log('org create failed', r.status(), await r.text()); process.exit(1) }
const org = await r.json()
console.log('org', org.id)

const browser = await chromium.launch()
const ctx = await browser.newContext({ viewport: { width: 1024, height: 768 }, locale: 'ru-RU' })
const page = await ctx.newPage()
page.on('console', m => { if (m.type() === 'error') console.log('CONSOLE ERR:', m.text()) })
page.on('pageerror', e => console.log('PAGE ERR:', e.message))
await page.goto(base + '/requests')
await page.getByTestId('login-username').fill(login)
await page.getByTestId('login-password').fill('Passw0rd-e2e')
await page.getByTestId('login-submit').click()
await page.getByTestId('console-page').waitFor()
await page.getByTestId('request-form').waitFor()
await page.getByTestId('request-form-route-map').waitFor()
const nodes = await page.locator('[data-testid^="request-form-route-map-node-"]').count()
const summary = await page.getByTestId('request-form-route-map-summary').innerText()
const options = await page.getByTestId('request-form-route-template').locator('option').count()
console.log('map nodes', nodes, '| summary:', summary, '| template options:', options)
await page.screenshot({ path: '/tmp/map-desktop.png', fullPage: true })
// выберем новый шаблон RT-... Mojave Outpost -> New Vegas
const val = await page.getByTestId('request-form-route-template').locator('option', { hasText: 'Mojave Outpost -> New Vegas' }).getAttribute('value')
await page.getByTestId('request-form-route-template').selectOption(val)
await page.waitForTimeout(300)
console.log('after select summary:', await page.getByTestId('request-form-route-map-summary').innerText())
console.log('active edges:', await page.locator('[data-testid^="request-form-route-map-edge-"]').count())
await page.screenshot({ path: '/tmp/map-desktop-selected.png', fullPage: true })
// Создать заявку по новому шаблону, проверить риск
await page.getByTestId('request-form-cargo-value').fill('1000')
await page.getByTestId('request-form-submit').click()
await page.getByTestId('trip-detail').waitFor()
await page.getByTestId('trip-status').waitFor()
console.log('created trip:', await page.getByTestId('trip-route-name').innerText())
console.log('risk:', await page.getByTestId('trip-recommendation').innerText().catch(()=>'(no rec)'))
await page.screenshot({ path: '/tmp/map-trip.png', fullPage: false })
console.log('trip map nodes:', await page.locator('[data-testid^="trip-route-map-node-"]').count())
await browser.close()
