import { Ui } from '../support/ui'

/**
 * Прокрутить элемент (по data-testid) в зону видимости и сделать пошаговый снимок.
 * Нужно для Pip-Boy 512×256 и длинных карточек/модалок: иначе в кадр не попадёт
 * проверяемый раздел (сводка, строка реестра, команда, манифест и т. п.).
 */
export async function snapAt(ui: Ui, testId: string, title: string): Promise<string> {
  await ui.page.getByTestId(testId).scrollIntoViewIfNeeded()
  return ui.snap(title)
}
