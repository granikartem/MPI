#!/usr/bin/env node
/**
 * Собирает walkthrough/index.html — навигационную галерею пошаговых снимков
 * «как пользоваться UI». Снимки создаются вызовами ui.snap() во время прогона.
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const walkDir = path.resolve(root, process.env.E2E_WALKTHROUGH_DIR ?? 'walkthrough')

function esc(value) {
  return String(value)
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
}

function slugify(value) {
  return value
    .toLowerCase()
    .replace(/[^a-z0-9а-яё]+/gi, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64)
}

// Точные названия сценариев из результатов прогона: каталог называется
// `<файл без .spec.ts>__<slug(название)>` — по этому ключу восстанавливаем заголовок.
const titleByDir = new Map()
const resultsFile = path.join(root, 'artifacts', 'results.json')
if (fs.existsSync(resultsFile)) {
  const report = JSON.parse(fs.readFileSync(resultsFile, 'utf8'))
  const visit = (suite) => {
    for (const spec of suite.specs ?? []) {
      const file = path.basename(spec.file ?? suite.file ?? '', '.spec.ts')
      titleByDir.set(`${file}__${slugify(spec.title)}`, spec.title)
    }
    for (const child of suite.suites ?? []) visit(child)
  }
  for (const suite of report.suites ?? []) visit(suite)
}

function pretty(dirName) {
  const [filePart, titlePart] = dirName.split('__')
  const exact = titleByDir.get(dirName)
  if (exact) {
    const m = exact.match(/^UC-(\d+)\s*·\s*(.+)$/)
    if (m) return { ucPart: `UC-${m[1]}`, title: m[2] }
    const n = exact.match(/^UC-(\d+)/i)
    return { ucPart: n ? `UC-${n[1]}` : '', title: exact }
  }
  const m = (titlePart ?? '').match(/uc-(\d+)[-__]?(.*)/i)
  return {
    ucPart: m ? `UC-${Number(m[1])}` : filePart,
    title: m && m[2] ? m[2].replaceAll('-', ' ').trim() : (titlePart ?? filePart).replaceAll('-', ' ').trim(),
  }
}

function ucNumber(dirName) {
  const m = dirName.match(/uc-(\d+)/i)
  return m ? Number(m[1]) : 999
}

if (!fs.existsSync(walkDir)) {
  console.error(`Нет каталога ${walkDir}. Сначала выполните npm test.`)
  process.exit(1)
}

const projects = fs
  .readdirSync(walkDir, { withFileTypes: true })
  .filter((entry) => entry.isDirectory())
  .map((entry) => entry.name)
  .sort((a, b) => (a === 'desktop' ? -1 : b === 'desktop' ? 1 : a.localeCompare(b)))

let totalShots = 0
const sections = []

for (const project of projects) {
  const projectDir = path.join(walkDir, project)
  const scenarios = fs
    .readdirSync(projectDir, { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name)
    .sort((a, b) => ucNumber(a) - ucNumber(b) || a.localeCompare(b))

  const scenarioHtml = []
  for (const scenario of scenarios) {
    const scenarioDir = path.join(projectDir, scenario)
    const files = fs
      .readdirSync(scenarioDir)
      .filter((file) => file.endsWith('.png'))
      .sort()
    if (files.length === 0) continue
    totalShots += files.length
    const { ucPart, title } = pretty(scenario)
    const shots = files
      .map((file, index) => {
        const caption = file.replace(/^\d+-/, '').replace(/\.png$/, '').replaceAll('-', ' ')
        const rel = `${project}/${scenario}/${file}`
        return `<figure style="--i:${index}">
  <a href="${esc(rel)}" target="_blank" rel="noopener"><img loading="lazy" src="${esc(rel)}" alt="${esc(caption)}"></a>
  <figcaption>${esc(file.slice(0, 2))} · ${esc(caption)}</figcaption>
</figure>`
      })
      .join('\n')
    const anchor = `${project}-${ucPart}`.replace(/[^a-z0-9-]/gi, '-')
    scenarioHtml.push(`<section class="scenario" id="${esc(anchor)}">
  <h3><span class="uc">${esc(ucPart.replace('uc-', 'UC-'))}</span> ${esc(title)} <small>${files.length} шаг(ов)</small></h3>
  <div class="shots">${shots}</div>
</section>`)
  }
  sections.push(`<section class="project" id="${esc(project)}">
  <h2>${project === 'desktop' ? 'ПК-терминал · 1024×768' : project === 'mobile' ? 'Мобильный Pip-Boy · 512×256' : esc(project)}</h2>
  ${scenarioHtml.join('\n')}
</section>`)
}

const html = `<!doctype html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>ИС «Караваны» — как пользоваться UI: пошаговые снимки Playwright</title>
<style>
  :root { color-scheme: dark; --bg:#10130f; --card:#182018; --border:#3c5a3c; --fg:#d8f5c8; --muted:#93a888; --bright:#7dff8a; }
  * { box-sizing: border-box; }
  body { margin:0; background:var(--bg); color:var(--fg); font:14px/1.45 ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
  header { padding:20px 28px; border-bottom:1px solid var(--border); position:sticky; top:0; background:rgba(16,19,15,.96); backdrop-filter:blur(6px); z-index:2; }
  h1 { margin:0 0 4px; font-size:20px; color:var(--bright); }
  header p { margin:0; color:var(--muted); }
  nav { padding:10px 28px; border-bottom:1px solid var(--border); display:flex; gap:16px; flex-wrap:wrap; }
  nav a { color:var(--bright); text-decoration:none; }
  nav a:hover { text-decoration:underline; }
  main { padding:8px 28px 60px; max-width:1500px; }
  .project h2 { margin:36px 0 12px; padding-bottom:8px; border-bottom:1px solid var(--border); color:var(--bright); }
  .scenario { background:var(--card); border:1px solid var(--border); border-radius:10px; padding:14px 16px; margin:16px 0; }
  .scenario h3 { margin:0 0 10px; font-size:15px; }
  .scenario .uc { color:var(--bright); }
  .scenario small { color:var(--muted); font-weight:normal; }
  .shots { display:grid; grid-template-columns:repeat(auto-fill,minmax(260px,1fr)); gap:12px; }
  figure { margin:0; background:#0b0e0b; border:1px solid #2a3d2a; border-radius:6px; overflow:hidden; }
  figure img { width:100%; display:block; }
  figcaption { padding:6px 8px; color:var(--muted); font-size:12px; border-top:1px solid #2a3d2a; }
  footer { padding:16px 28px; color:var(--muted); border-top:1px solid var(--border); }
  @media (max-width:600px) { .shots { grid-template-columns:1fr; } main, header, nav { padding-left:14px; padding-right:14px; } }
</style>
</head>
<body>
<header>
  <h1>ИС «Караваны» — как пользоваться UI</h1>
  <p>Пошаговые снимки Playwright-сценариев: все 34 UC на ПК (1024×768) и на мобильном Pip-Boy (512×256). Всего снимков: ${totalShots}.</p>
</header>
<nav>
  ${projects.map((p) => `<a href="#${esc(p)}">${p === 'desktop' ? 'ПК · desktop' : p === 'mobile' ? 'Pip-Boy · mobile' : esc(p)}</a>`).join('\n  ')}
  <a href="../docs/ManualUiScenarios.md">Руководство «прогнать руками»</a>
</nav>
<main>
${sections.join('\n')}
</main>
<footer>Снимки созданы вызовами ui.snap() при выполнении tests/e2e. Пересобрать: npm run walkthrough.</footer>
</body>
</html>
`

fs.writeFileSync(path.join(walkDir, 'index.html'), html, 'utf8')
console.log(`Галерея: ${path.join(walkDir, 'index.html')} (${projects.length} профиля, ${totalShots} снимков)`)
