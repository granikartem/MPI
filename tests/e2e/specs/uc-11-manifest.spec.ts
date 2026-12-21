import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'

/**
 * UC-11: кладовщик создаёт груз-манифест в карточке заявки.
 * «Создать манифест» → две позиции (наименование, количество, единица, упаковка, пломба)
 * через «+ позиция», примечание → «Сохранить манифест» → таблица manifest-table и note.
 * Дополнительно: пустое обязательное наименование блокируется браузерной валидацией.
 */
test('UC-11 · Создание груз-манифеста кладовщиком', async ({ seed, ui }) => {
  const page = ui.page
  const seal = 'SEAL-E2E-001'
  const note = 'Примечание к приёмке: пломба целая, UC-11'
  const id = await seed.createRequest({ cargoDescription: 'UC-11 груз для манифеста', cargoValueCaps: 1000 })

  await ui.login(seed.org, 'WAREHOUSE_KEEPER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId(`registry-row-${id}`)).toBeVisible()
  await ui.openTrip(id)

  // Манифеста ещё нет — кладовщику доступна кнопка «Создать манифест».
  await expect(page.getByTestId('manifest-empty')).toContainText('Манифест пока не создан.')
  await expect(page.getByTestId('manifest-edit')).toContainText('Создать манифест')
  await expect(page.getByTestId('manifest-table')).toHaveCount(0)
  await snapAt(ui, 'manifest-empty', 'Карточка заявки: манифеста ещё нет, доступно «Создать манифест»')

  await page.getByTestId('manifest-edit').click()
  const manifestForm = page.getByTestId('manifest-form')
  await expect(manifestForm).toBeVisible()
  await expect(page.getByTestId('manifest-item-0')).toBeVisible()

  // Позиция 1.
  await page.getByTestId('manifest-item-0-name').fill('Ящики с консервами')
  await page.getByTestId('manifest-item-0-quantity').fill('10')
  await page.getByTestId('manifest-item-0-unit').fill('шт.')
  await page.getByTestId('manifest-item-0-packaging').fill('ящик')
  await page.getByTestId('manifest-item-0-seal').fill(seal)

  // Позиция 2 добавляется кнопкой «+ позиция».
  await page.getByTestId('manifest-item-add').click()
  await expect(page.getByTestId('manifest-item-1')).toBeVisible()
  await page.getByTestId('manifest-item-1-name').fill('Канистры с водой')
  await page.getByTestId('manifest-item-1-quantity').fill('5')
  await page.getByTestId('manifest-item-1-unit').fill('шт.')
  await page.getByTestId('manifest-item-1-packaging').fill('канистра')
  await page.getByTestId('manifest-item-1-seal').fill(seal)

  await page.getByTestId('manifest-note').fill(note)
  await snapAt(ui, 'manifest-item-1', 'Форма манифеста: две позиции, единицы, упаковка, пломба и примечание')

  await page.getByTestId('manifest-save').click()
  await expect(manifestForm).toHaveCount(0)

  // Таблица сохранённого манифеста и примечание.
  await expect(page.getByTestId('manifest-table')).toBeVisible()
  await expect(page.getByTestId('manifest-row-0-name')).toHaveText('Ящики с консервами')
  await expect(page.getByTestId('manifest-row-0-quantity')).toHaveText('10 шт.')
  await expect(page.getByTestId('manifest-row-0-packaging')).toHaveText('ящик')
  await expect(page.getByTestId('manifest-row-0-seal')).toHaveText(seal)
  await expect(page.getByTestId('manifest-row-1-name')).toHaveText('Канистры с водой')
  await expect(page.getByTestId('manifest-row-1-quantity')).toHaveText('5 шт.')
  await expect(page.getByTestId('manifest-row-1-packaging')).toHaveText('канистра')
  await expect(page.getByTestId('manifest-row-1-seal')).toHaveText(seal)
  await expect(page.getByTestId('manifest-note-text')).toContainText(note)
  await expect(page.getByTestId('manifest-empty')).toHaveCount(0)
  await expect(page.getByTestId('manifest-edit')).toContainText('Редактировать манифест')
  await snapAt(ui, 'manifest-table', 'Манифест сохранён: таблица позиций, пломбы и примечание')

  // Сохранённый манифест виден после повторного открытия карточки.
  await ui.closeTripCard()
  await ui.openTrip(id)
  await expect(page.getByTestId('manifest-table')).toBeVisible()
  await expect(page.getByTestId('manifest-row-1-name')).toHaveText('Канистры с водой')
  await expect(page.getByTestId('manifest-note-text')).toContainText(note)
  await snapAt(ui, 'manifest-table', 'После повторного открытия карточки манифест на месте')

  // Браузерная валидация: пустое наименование позиции не сохраняется.
  await page.getByTestId('manifest-edit').click()
  await expect(manifestForm).toBeVisible()
  await page.getByTestId('manifest-item-0-name').fill('')
  await page.getByTestId('manifest-save').click()
  await expect(manifestForm).toBeVisible()
  await expect(page.getByTestId('manifest-error')).toHaveCount(0)
  expect(
    await page.getByTestId('manifest-item-0-name').evaluate((el) => (el as HTMLInputElement).validity.valueMissing),
  ).toBe(true)
  await snapAt(ui, 'manifest-item-0-name', 'Пустое наименование позиции: браузерная валидация не даёт сохранить манифест')
  await page.getByTestId('manifest-cancel').click()
  await expect(manifestForm).toHaveCount(0)
  await expect(page.getByTestId('manifest-row-0-name')).toHaveText('Ящики с консервами')

  // Манифест сохранён на сервере с обеими позициями.
  const prep = await seed.getPreparation(id)
  expect(prep.manifest.items.map((item: any) => item.name)).toEqual(['Ящики с консервами', 'Канистры с водой'])
  expect(prep.manifest.items.map((item: any) => item.quantity)).toEqual([10, 5])
  expect(prep.manifest.items.map((item: any) => item.sealCode)).toEqual([seal, seal])
  expect(prep.manifest.note).toBe(note)
  await snapAt(ui, 'manifest-table', 'Итог: манифест из двух позиций в карточке рейса')
})
