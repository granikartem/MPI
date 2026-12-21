#!/usr/bin/env node
/**
 * Собирает docs/PlaywrightCoverage.md из artifacts/results.json (JSON-репорт Playwright).
 * Таблица: UC → файл спеки → сценарий → статус в desktop и mobile.
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const resultsFile = path.join(root, 'artifacts', 'results.json')
const outFile = path.resolve(root, '..', '..', 'docs', 'PlaywrightCoverage.md')

if (!fs.existsSync(resultsFile)) {
  console.error(`Нет ${resultsFile}. Сначала выполните npm test.`)
  process.exit(1)
}

const report = JSON.parse(fs.readFileSync(resultsFile, 'utf8'))
const specs = []

function walkSuite(suite, fileHint) {
  const file = suite.file ?? fileHint
  for (const spec of suite.specs ?? []) {
    specs.push({ file: file ?? spec.file ?? '', title: spec.title, tests: spec.tests ?? [] })
  }
  for (const child of suite.suites ?? []) walkSuite(child, file)
}
for (const suite of report.suites ?? []) walkSuite(suite, '')

const projectNames = [...new Set(specs.flatMap((s) => s.tests.map((t) => t.projectName)))].sort((a, b) =>
  a === 'desktop' ? -1 : b === 'desktop' ? 1 : a.localeCompare(b),
)

function statusOf(spec, project) {
  const tests = spec.tests.filter((t) => t.projectName === project)
  if (tests.length === 0) return '—'
  const statuses = tests.map((t) => t.status ?? t.results?.at(-1)?.status)
  if (statuses.every((s) => s === 'expected')) return '✅ passed'
  if (statuses.some((s) => s === 'unexpected')) return '❌ failed'
  if (statuses.every((s) => s === 'skipped')) return '⏭ skipped'
  if (statuses.some((s) => s === 'flaky')) return '⚠ flaky'
  return statuses.join(', ')
}

function ucOf(spec) {
  const m = spec.title.match(/^UC-(\d+)/)
  if (m) return Number(m[1])
  const f = spec.file.match(/uc-(\d+)/)
  return f ? Number(f[1]) : 0
}

specs.sort((a, b) => ucOf(a) - ucOf(b) || a.title.localeCompare(b.title))

const byUc = new Map()
for (const spec of specs) {
  const uc = ucOf(spec)
  if (!byUc.has(uc)) byUc.set(uc, [])
  byUc.get(uc).push(spec)
}

const stats = report.stats ?? {}
const runAt = new Date(fs.statSync(resultsFile).mtimeMs).toLocaleString('ru-RU')
const ucCovered = [...byUc.keys()].filter((n) => n >= 1 && n <= 34).sort((a, b) => a - b)

const lines = []
lines.push('# Покрытие UC Playwright-сценариями')
lines.push('')
lines.push('Сформировано автоматически из `tests/e2e/artifacts/results.json` (`npm run coverage`).')
lines.push('')
lines.push(`- Прогон: **${runAt}**; проекты: \`desktop\` (1024×768) и \`mobile\` (Pip-Boy 512×256, touch).`)
lines.push(`- Всего тестов (запусков с учётом проектов): **${stats.expected ?? '?'}** passed, **${stats.unexpected ?? 0}** failed, **${stats.flaky ?? 0}** flaky, **${stats.skipped ?? 0}** skipped.`)
lines.push(`- Покрыто прецедентов: **${ucCovered.length}/34** (${ucCovered.length ? `UC-${ucCovered[0]}…UC-${ucCovered.at(-1)}` : '—'}).`)
lines.push('- Каждый сценарий выполняется в обоих проектах; шаги и снимки — в `tests/e2e/playwright-report/index.html` и `tests/e2e/walkthrough/index.html`.')
lines.push('')
lines.push('| UC | Файл сценария | Сценарий | desktop | mobile |')
lines.push('| --- | --- | --- | --- | --- |')
for (const spec of specs) {
  const uc = ucOf(spec)
  const file = spec.file.replace(/\\/g, '/').split('/').pop() ?? ''
  const cells = projectNames.map((p) => statusOf(spec, p))
  const link = `[${file}](../tests/e2e/specs/${file})`
  lines.push(`| ${uc > 0 ? 'UC-' + uc : '—'} | ${link} | ${spec.title.replaceAll('|', '\\|')} | ${cells.join(' | ')} |`)
}
lines.push('')

// Сводка по UC: сколько сценариев и все ли зелёные.
lines.push('## Сводка по прецедентам')
lines.push('')
lines.push('| UC | Сценариев | desktop | mobile |')
lines.push('| --- | ---: | --- | --- |')
for (let n = 1; n <= 34; n++) {
  const list = byUc.get(n) ?? []
  if (list.length === 0) {
    lines.push(`| UC-${n} | 0 | ❌ нет сценария | ❌ нет сценария |`)
    continue
  }
  const summary = projectNames
    .map((p) => {
      const all = list.flatMap((s) => s.tests.filter((t) => t.projectName === p))
      const passed = all.filter((t) => t.status === 'expected').length
      return `${passed}/${all.length} passed`
    })
    .join(' | ')
  lines.push(`| UC-${n} | ${list.length} | ${summary} |`)
}
lines.push('')
lines.push('## Непокрытые и отложенные сценарии')
lines.push('')
const missing = []
for (let n = 1; n <= 34; n++) if (!byUc.has(n)) missing.push(`UC-${n}`)
lines.push(missing.length ? `Нет сценариев: ${missing.join(', ')}.` : 'Все 34 прецедента покрыты хотя бы одним сценарием.')
const notGreen = specs.filter((s) => projectNames.some((p) => statusOf(s, p).includes('❌')))
if (notGreen.length) {
  lines.push('')
  lines.push('Сценарии со статусом failed:')
  for (const s of notGreen) lines.push(`- ${s.title} (${s.file.replace(/\\/g, '/').split('/').pop()})`)
}
lines.push('')
lines.push('> Ручной прогон каждого UC описан в [ManualUiScenarios.md](ManualUiScenarios.md);')
lines.push('> итог проверки TestPlan — в [TestPlanReview.md](TestPlanReview.md).')
lines.push('')

fs.writeFileSync(outFile, lines.join('\n'), 'utf8')
console.log(`Матрица покрытия: ${outFile} (${specs.length} сценариев, ${ucCovered.length}/34 UC)`)
