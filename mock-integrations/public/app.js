/* Wasteland Intel // NCR — пульт мок-сервиса. Без зависимостей, обычный ES2020. */
(() => {
  'use strict';

  const POLL_MS = 1000;
  const $ = (id) => document.getElementById(id);

  const ui = {
    snapshot: null,
    busy: false,
    pollInFlight: false,
    offline: false,
    serverSkewMs: 0,
    manualDirty: false,
    randomDirty: false,
    faultsDirty: false,
    manualBase: '',
    randomBase: '',
    faultsBase: '',
    currentSig: '',
    segmentState: new Map(),
    tollState: null,
    presetsJson: '',
    pollTimer: null,
  };

  const MODE_HELP = {
    manual: 'Оператор задаёт значения вручную: форма ниже → «Применить». Выдача статична до следующего применения.',
    random: 'Уровни и тарифы перегенерируются по таймеру, asOf = момент генерации. Скорость и диапазоны — в панели «Случайный режим».',
  };
  const SOURCE_LABEL = { manual: 'ручной', random: 'случайный', preset: 'пресет', default: 'дефолт' };

  // ------------------------------------------------------------------ утилиты

  const esc = (value) => String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
  }[ch]));

  function plural(n, one, few, many) {
    const mod10 = n % 10;
    const mod100 = n % 100;
    if (mod10 === 1 && mod100 !== 11) return `${n} ${one}`;
    if (mod10 >= 2 && mod10 <= 4 && (mod100 < 10 || mod100 >= 20)) return `${n} ${few}`;
    return `${n} ${many}`;
  }

  function levelTone(level) {
    if (level <= 1) return 'low';
    if (level <= 3) return 'mid';
    return 'high';
  }

  function pad2(n) {
    return String(n).padStart(2, '0');
  }

  function localStamp(iso) {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return String(iso ?? '—');
    return `${pad2(d.getDate())}.${pad2(d.getMonth() + 1)}.${d.getFullYear()} ${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`;
  }

  function shortTime(iso) {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return String(iso ?? '—');
    return `${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`;
  }

  const ISO_OFFSET_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?(?:Z|[+-]\d{2}:?\d{2})$/;

  function isIsoAsOf(value) {
    return typeof value === 'string' && ISO_OFFSET_RE.test(value.trim()) && Number.isFinite(Date.parse(value.trim()));
  }

  // -------------------------------------------------------------------- сеть

  async function api(path, options = {}) {
    const init = {
      method: options.method || 'GET',
      cache: 'no-store',
      headers: { Accept: 'application/json' },
    };
    if (options.body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(options.body);
    }
    const res = await fetch(path, init);
    let data = null;
    try {
      data = await res.json();
    } catch {
      /* не-JSON ответ — обработаем ниже */
    }
    if (!res.ok) {
      const error = new Error((data && (data.error || data.message)) || `HTTP ${res.status}`);
      error.status = res.status;
      error.data = data;
      throw error;
    }
    return data;
  }

  function toast(message, kind = 'ok', timeout = 4200) {
    const stack = $('toast-stack');
    if (!stack || !message) return;
    const el = document.createElement('div');
    el.className = `toast${kind === 'error' ? ' is-error' : kind === 'info' ? ' is-info' : ''}`;
    el.setAttribute('role', kind === 'error' ? 'alert' : 'status');
    el.textContent = message;
    stack.appendChild(el);
    setTimeout(() => {
      el.classList.add('is-leaving');
      setTimeout(() => el.remove(), 350);
    }, timeout);
  }

  function errorText(error) {
    if (error && error.status) return error.message || `Ошибка HTTP ${error.status}`;
    if (error && error.message && error.message !== 'Failed to fetch') return error.message;
    return 'Нет связи с мок-сервисом — проверьте, что server.js запущен';
  }

  // ------------------------------------------------------------ отрисовка UI

  function setConnection(ok) {
    const pill = $('conn-pill');
    if (!pill) return;
    pill.classList.toggle('is-online', ok);
    pill.classList.toggle('is-offline', !ok);
    $('conn-text').textContent = ok ? 'СВЯЗЬ · ОПРОС 1 с' : 'НЕТ СВЯЗИ · ПОВТОР…';
    if (!ok) {
      ui.offline = true;
      if (!ui.snapshot) {
        $('current-empty').textContent = 'Нет связи с мок-сервисом — повторяем запрос…';
        $('current-empty').hidden = false;
      }
    } else if (ui.offline) {
      ui.offline = false;
      toast('Связь с мок-сервисом восстановлена', 'info', 2500);
    }
  }

  function renderPresets(presets) {
    $('preset-buttons').innerHTML = (presets || []).map((preset) => `
      <button type="button" class="preset-btn" data-preset="${esc(preset.id)}" data-testid="preset-${esc(preset.id)}" title="${esc(preset.hint)}">
        <span class="preset-name">${esc(preset.label)}</span>
        <span class="preset-hint">${esc(preset.hint)}</span>
      </button>`).join('');
  }

  function updateModeUi(snap) {
    const manualBtn = $('mode-manual');
    const randomBtn = $('mode-random');
    manualBtn.classList.toggle('is-active', snap.mode === 'manual');
    randomBtn.classList.toggle('is-active', snap.mode === 'random');
    manualBtn.setAttribute('aria-pressed', String(snap.mode === 'manual'));
    randomBtn.setAttribute('aria-pressed', String(snap.mode === 'random'));
    $('mode-help').textContent = MODE_HELP[snap.mode] || '';
    $('mode-pill').dataset.mode = snap.mode;
    const paused = snap.mode === 'random' && !snap.random.enabled;
    $('mode-pill').textContent = `РЕЖИМ: ${snap.mode === 'random' ? 'СЛУЧАЙНЫЙ' : 'РУЧНОЙ'}${paused ? ' · ПАУЗА' : ''}`;
    $('stat-mode').textContent = snap.mode === 'manual'
      ? 'РУЧНОЙ'
      : (snap.random.enabled ? 'СЛУЧАЙНЫЙ · АВТО' : 'СЛУЧАЙНЫЙ · ПАУЗА');
    $('stat-auto').textContent = snap.mode === 'manual'
      ? 'ВЫКЛ · ручной'
      : (snap.random.enabled ? `ВКЛ · ${snap.random.intervalSec} с` : 'ПАУЗА');
  }

  function updateCurrentMeta(snap) {
    $('stat-asof').textContent = snap.current.asOf;
    $('stat-asof').title = `asOf данных: ${snap.current.asOf}`;
    $('stat-updated').textContent = localStamp(snap.current.updatedAt);
    $('stat-updated').title = snap.current.updatedAt;
    $('current-source').textContent = SOURCE_LABEL[snap.current.source] || snap.current.source;
    $('current-asof').textContent = snap.current.asOf;
    $('current-updated').textContent = shortTime(snap.current.updatedAt);
    $('current-updated').title = snap.current.updatedAt;
  }

  function segmentCardHtml(segment, { fresh = false, hidden = false } = {}) {
    const level = segment.threatLevel;
    const tone = levelTone(level);
    const cells = Array.from({ length: 5 }, (_, i) => `<i${i < level ? ' class="on"' : ''}></i>`).join('');
    const chips = (segment.threats || []).map((threat) => `<span class="threat-chip">${esc(threat)}</span>`).join('');
    return `<article class="seg-card${fresh ? ' is-fresh' : ''}" data-segment="${esc(segment.segment)}" data-level="${level}" data-tone="${tone}" data-testid="current-seg-${esc(segment.segment)}"${hidden ? ' hidden' : ''}>
      <div class="seg-card-top">
        <span class="seg-name">${esc(segment.segment)}</span>
        <span class="lvl-num">${level}<small>/5</small></span>
      </div>
      <div class="lvl-meter" role="img" aria-label="Уровень угрозы ${level} из 5">${cells}</div>
      <div class="threat-list">${chips}</div>
    </article>`;
  }

  function renderCurrentSegments(snap, fresh = new Set()) {
    const host = $('current-segments');
    const q = $('current-filter').value.trim().toLowerCase();
    let shown = 0;
    host.innerHTML = snap.current.segments.map((segment) => {
      const haystack = `${segment.segment} ${(segment.threats || []).join(' ')}`.toLowerCase();
      const matches = !q || haystack.includes(q);
      if (matches) shown += 1;
      return segmentCardHtml(segment, { fresh: fresh.has(segment.segment), hidden: !matches });
    }).join('');
    const total = snap.current.segments.length;
    $('current-count').textContent = q ? `${shown} / ${total}` : plural(total, 'участок', 'участка', 'участков');
    $('current-empty').textContent = total === 0 ? 'Сервер не вернул ни одного участка.' : 'Нет участков под фильтр.';
    $('current-empty').hidden = shown > 0;
  }

  function renderCurrentTolls(snap) {
    const prev = ui.tollState;
    const next = {};
    const fresh = new Set();
    $('current-tolls').innerHTML = snap.gates.map((gate) => {
      const amount = snap.current.tolls[gate.code];
      next[gate.code] = String(amount);
      if (prev && prev[gate.code] !== undefined && prev[gate.code] !== next[gate.code]) fresh.add(gate.code);
      return `<span class="toll-pill${fresh.has(gate.code) ? ' is-fresh' : ''}" title="${esc(gate.name)}" data-testid="current-toll-${esc(gate.code)}"><span class="toll-code">${esc(gate.code)}</span><b class="toll-amount">${esc(amount)}</b><span class="toll-cur">CAPS</span></span>`;
    }).join('');
    ui.tollState = next;
  }

  function updateCurrent(snap) {
    updateCurrentMeta(snap);
    const sig = JSON.stringify([snap.current.asOf, snap.current.segments, snap.current.tolls, snap.current.source]);
    if (sig === ui.currentSig) return;
    ui.currentSig = sig;

    const fresh = new Set();
    const nextState = new Map();
    for (const segment of snap.current.segments) {
      const state = `${segment.threatLevel}|${(segment.threats || []).join(',')}`;
      nextState.set(segment.segment, state);
      if (ui.segmentState.has(segment.segment) && ui.segmentState.get(segment.segment) !== state) {
        fresh.add(segment.segment);
      }
    }
    ui.segmentState = nextState;

    renderCurrentSegments(snap, fresh);
    renderCurrentTolls(snap);
    $('current-json').textContent = JSON.stringify({ asOf: snap.current.asOf, segments: snap.current.segments }, null, 2);
  }

  // ------------------------------------------------------------ ручная форма

  function renderManualForm(manual) {
    const gates = (ui.snapshot && ui.snapshot.gates) || [];
    $('manual-asof').value = manual.asOf;
    $('manual-segments').innerHTML = manual.segments.map((segment, index) => {
      const options = [0, 1, 2, 3, 4, 5].map((level) => `<option value="${level}"${level === segment.threatLevel ? ' selected' : ''}>${level}</option>`).join('');
      return `<div class="manual-row" data-segment="${esc(segment.segment)}" data-level="${segment.threatLevel}">
        <span class="manual-seg-name" title="${esc(segment.segment)}">${esc(segment.segment)}</span>
        <select id="manual-level-${index}" class="level-select" data-field="level" data-testid="manual-seg-${esc(segment.segment)}-level" aria-label="Уровень угрозы: ${esc(segment.segment)}">${options}</select>
        <input id="manual-threats-${index}" class="threats-input" data-field="threats" data-testid="manual-seg-${esc(segment.segment)}-threats" type="text" value="${esc((segment.threats || []).join(', '))}" placeholder="RAIDERS, LEGION" spellcheck="false" autocomplete="off" aria-label="Угрозы: ${esc(segment.segment)}">
      </div>`;
    }).join('');

    $('manual-tolls').innerHTML = gates.map((gate) => {
      const value = manual.tolls[gate.code] ?? '';
      return `<div class="toll-field">
        <label for="manual-toll-${esc(gate.code)}" title="${esc(gate.name)}">${esc(gate.code)}<small>${esc(gate.name)}</small></label>
        <div class="toll-input-wrap">
          <input id="manual-toll-${esc(gate.code)}" data-gate="${esc(gate.code)}" data-testid="manual-toll-${esc(gate.code)}" type="number" min="0" max="1000000000" step="0.01" inputmode="decimal" class="mono" value="${esc(value)}">
          <span>CAPS</span>
        </div>
      </div>`;
    }).join('');

    ui.manualBase = JSON.stringify(manual);
    applyManualFilter();
    updateAsOfHint();
    updateManualDirtyHint();
  }

  function applyManualFilter() {
    if (!ui.snapshot) return;
    const rows = Array.from($('manual-segments').children);
    const q = $('manual-filter').value.trim().toLowerCase();
    let shown = 0;
    for (const row of rows) {
      const name = (row.dataset.segment || '').toLowerCase();
      const threats = (row.querySelector('.threats-input')?.value || '').toLowerCase();
      const matches = !q || name.includes(q) || threats.includes(q);
      row.hidden = !matches;
      if (matches) shown += 1;
    }
    $('manual-empty').hidden = shown > 0 || rows.length === 0;
    $('manual-count').textContent = q ? `${shown} / ${rows.length}` : plural(rows.length, 'участок', 'участка', 'участков');
  }

  function readManualForm() {
    const segments = Array.from($('manual-segments').querySelectorAll('.manual-row')).map((row) => {
      const raw = row.querySelector('.threats-input')?.value || '';
      const threats = raw.split(',').map((part) => part.trim().toUpperCase().replace(/\s+/g, '_')).filter(Boolean);
      return {
        segment: row.dataset.segment,
        threatLevel: Number(row.querySelector('.level-select')?.value),
        threats: [...new Set(threats)],
      };
    });
    const tolls = {};
    for (const input of $('manual-tolls').querySelectorAll('input[data-gate]')) {
      const raw = input.value.trim();
      tolls[input.dataset.gate] = raw === '' ? NaN : Number(raw);
    }
    return { asOf: $('manual-asof').value.trim(), segments, tolls };
  }

  function validateManualPayload(payload) {
    if (!isIsoAsOf(payload.asOf)) {
      return 'asOf: нужен ISO-8601 с offset, например 2287-10-21T08:00:00+00:00';
    }
    for (const segment of payload.segments) {
      if (!Number.isInteger(segment.threatLevel) || segment.threatLevel < 0 || segment.threatLevel > 5) {
        return `Участок ${segment.segment}: уровень — целое число 0..5`;
      }
      if (segment.threats.length === 0) {
        return `Участок ${segment.segment}: укажите хотя бы одну угрозу через запятую`;
      }
      if (segment.threats.length > 20) {
        return `Участок ${segment.segment}: слишком много угроз (максимум 20)`;
      }
      if (segment.threats.some((threat) => threat.length > 48)) {
        return `Участок ${segment.segment}: метка угрозы длиннее 48 символов`;
      }
    }
    for (const [code, value] of Object.entries(payload.tolls)) {
      if (!Number.isFinite(value)) return `Тариф ${code}: укажите сумму`;
      if (value < 0 || value > 1000000000) return `Тариф ${code}: сумма от 0 до 1 000 000 000`;
      if (Math.abs(value * 100 - Math.round(value * 100)) > 1e-6) return `Тариф ${code}: не более 2 знаков после запятой`;
    }
    return null;
  }

  function updateManualDirtyHint() {
    const hint = $('manual-dirty-hint');
    hint.textContent = ui.manualDirty ? 'есть неприменённые изменения — нажмите «Применить»' : '';
    hint.classList.toggle('is-dirty', ui.manualDirty);
  }

  function updateAsOfHint() {
    const box = $('asof-warning');
    const raw = $('manual-asof').value.trim();
    if (!raw) {
      box.hidden = true;
      return;
    }
    const parsed = Date.parse(raw);
    if (!Number.isFinite(parsed)) {
      box.hidden = false;
      box.textContent = '⚠ asOf не распознан — нужен ISO-8601 с offset, например 2287-10-21T08:00:00+00:00';
      return;
    }
    const hours = (Date.now() - parsed) / 3600000;
    if (hours > 24) {
      box.hidden = false;
      box.textContent = `⚠ asOf старше 24 ч (${hours.toFixed(1)} ч назад): риск получит статус STALE, тарифы NCR будут отклонены как Н/Д.`;
    } else {
      box.hidden = true;
    }
  }

  // ----------------------------------------------------------- случайный режим

  function updateSpeedButtons(intervalSec) {
    document.querySelectorAll('.speed-btn').forEach((btn) => {
      btn.classList.toggle('is-current', Number(btn.dataset.speed) === intervalSec);
    });
  }

  function fillRandomForm(random) {
    $('random-interval').value = String(random.intervalSec);
    $('random-level-min').value = String(random.levelMin);
    $('random-level-max').value = String(random.levelMax);
    $('random-toll-min').value = String(random.tollMin);
    $('random-toll-max').value = String(random.tollMax);
    updateSpeedButtons(random.intervalSec);
    ui.randomBase = JSON.stringify(random);
    updateRandomDirtyHint();
  }

  function updateRandomToggleUi(snap) {
    $('random-toggle').checked = Boolean(snap.autoActive);
    const hint = $('random-toggle-hint');
    if (snap.mode === 'manual') hint.textContent = 'выключено · ручной режим';
    else if (snap.random.enabled) hint.textContent = `активно · тик каждые ${snap.random.intervalSec} с`;
    else hint.textContent = 'пауза · таймер остановлен';
  }

  function readRandomForm() {
    const num = (id) => {
      const raw = $(id).value.trim();
      return raw === '' ? NaN : Number(raw);
    };
    return {
      intervalSec: num('random-interval'),
      levelMin: Number($('random-level-min').value),
      levelMax: Number($('random-level-max').value),
      tollMin: num('random-toll-min'),
      tollMax: num('random-toll-max'),
    };
  }

  function validateRandomPayload(r) {
    if (!Number.isInteger(r.intervalSec) || r.intervalSec < 1 || r.intervalSec > 120) {
      return 'Скорость: целое число секунд от 1 до 120';
    }
    for (const key of ['levelMin', 'levelMax']) {
      if (!Number.isInteger(r[key]) || r[key] < 0 || r[key] > 5) return 'Диапазон уровней: целые числа от 0 до 5';
    }
    if (r.levelMin > r.levelMax) return 'Диапазон уровней: «от» не может быть больше «до»';
    for (const key of ['tollMin', 'tollMax']) {
      if (!Number.isFinite(r[key])) return 'Диапазон тарифов: укажите числа';
      if (r[key] < 0 || r[key] > 1000000000) return 'Диапазон тарифов: суммы от 0 до 1 000 000 000';
      if (Math.abs(r[key] * 100 - Math.round(r[key] * 100)) > 1e-6) return 'Диапазон тарифов: не более 2 знаков после запятой';
    }
    if (r.tollMin > r.tollMax) return 'Диапазон тарифов: «от» не может быть больше «до»';
    return null;
  }

  function updateRandomDirtyHint() {
    const hint = $('random-dirty-hint');
    hint.textContent = ui.randomDirty ? 'настройки изменены — нажмите «Применить настройки»' : '';
    hint.classList.toggle('is-dirty', ui.randomDirty);
  }

  // ------------------------------------------------------------- инъекция сбоев

  function fillFaultsForm(faults) {
    $('fault-error503').checked = Boolean(faults.error503);
    $('fault-delay').value = String(faults.delayMs);
    ui.faultsBase = JSON.stringify(faults);
    updateFaultsDirtyHint();
  }

  function updateFaultsDirtyHint() {
    const hint = $('faults-dirty-hint');
    hint.textContent = ui.faultsDirty ? 'изменения не применены' : '';
    hint.classList.toggle('is-dirty', ui.faultsDirty);
  }

  function updateFaultBanner(snap) {
    const banner = $('fault-banner');
    const parts = [];
    if (snap.faults.error503) parts.push('ответ 503 Service Unavailable');
    if (snap.faults.delayMs > 0) parts.push(`задержка ${snap.faults.delayMs} мс`);
    banner.hidden = parts.length === 0;
    if (parts.length > 0) {
      $('fault-banner-text').textContent = `ИНЪЕКЦИЯ СБОЕВ АКТИВНА: ${parts.join(' · ')} — только для /threats и /ncr/tolls/*; UI и /__mock/* работают штатно.`;
    }
  }

  // -------------------------------------------------------- синхронизация форм

  function syncManualForm(snap) {
    const serverManual = JSON.stringify(snap.manual);
    if (!ui.manualDirty && serverManual !== ui.manualBase) {
      renderManualForm(snap.manual);
    }
  }

  function syncRandomForm(snap) {
    const serverRandom = JSON.stringify(snap.random);
    if (!ui.randomDirty && serverRandom !== ui.randomBase) {
      fillRandomForm(snap.random);
    }
    updateRandomToggleUi(snap);
  }

  function syncFaultsForm(snap) {
    const serverFaults = JSON.stringify(snap.faults);
    if (!ui.faultsDirty && serverFaults !== ui.faultsBase) {
      fillFaultsForm(snap.faults);
    }
  }

  // ------------------------------------------------------- снимок и таймеры

  function applySnapshot(snap) {
    ui.snapshot = snap;
    ui.serverSkewMs = Date.parse(snap.serverTime) - Date.now() || 0;

    setConnection(true);
    updateModeUi(snap);
    updateCurrent(snap);

    const presetsJson = JSON.stringify(snap.presets || []);
    if (presetsJson !== ui.presetsJson) {
      ui.presetsJson = presetsJson;
      renderPresets(snap.presets || []);
    }

    syncManualForm(snap);
    syncRandomForm(snap);
    syncFaultsForm(snap);
    updateFaultBanner(snap);
    updateCountdown();
  }

  function updateCountdown() {
    const snap = ui.snapshot;
    const nextEl = $('stat-next');
    const indicator = $('tick-indicator');
    if (!snap) {
      nextEl.textContent = '—';
      indicator.textContent = '—';
      return;
    }
    if (snap.autoActive && snap.nextTickAt) {
      const nowServer = Date.now() + ui.serverSkewMs;
      const remainingMs = Math.max(0, Date.parse(snap.nextTickAt) - nowServer);
      const secs = (remainingMs / 1000).toFixed(1).replace('.', ',');
      nextEl.textContent = `через ${secs} с`;
      indicator.textContent = `АВТООБНОВЛЕНИЕ АКТИВНО · следующий тик через ${secs} с · интервал ${snap.random.intervalSec} с`;
      indicator.classList.add('is-active');
      indicator.classList.remove('is-paused');
    } else if (snap.mode === 'random') {
      nextEl.textContent = '— пауза';
      indicator.textContent = 'ПАУЗА · автообновление выключено — включите тумблер или нажмите «Перегенерировать сейчас»';
      indicator.classList.remove('is-active');
      indicator.classList.add('is-paused');
    } else {
      nextEl.textContent = '—';
      indicator.textContent = 'РУЧНОЙ РЕЖИМ · автообновление неактивно';
      indicator.classList.remove('is-active');
      indicator.classList.remove('is-paused');
    }
  }

  let pollTimer = null;

  async function poll() {
    if (ui.busy || ui.pollInFlight) return;
    ui.pollInFlight = true;
    try {
      const snap = await api('/__mock/state');
      if (!ui.busy) {
        applySnapshot(snap);
        setConnection(true);
      }
    } catch {
      setConnection(false);
    } finally {
      ui.pollInFlight = false;
    }
  }

  // ------------------------------------------------------------- мутации API

  async function mutate(request, options = {}) {
    if (ui.busy) return null;
    ui.busy = true;
    document.body.classList.add('is-busy');
    try {
      const snap = await request();
      if (typeof options.beforeApply === 'function') options.beforeApply(snap);
      applySnapshot(snap);
      if (options.success) {
        const message = typeof options.success === 'function' ? options.success(snap) : options.success;
        if (message) toast(message, 'ok');
      }
      return snap;
    } catch (error) {
      toast(`Ошибка: ${errorText(error)}`, 'error', 6500);
      return null;
    } finally {
      ui.busy = false;
      document.body.classList.remove('is-busy');
    }
  }

  async function submitManual() {
    if (ui.busy || !ui.snapshot) return;
    const payload = readManualForm();
    const error = validateManualPayload(payload);
    if (error) {
      toast(error, 'error', 6500);
      return;
    }
    await mutate(() => api('/__mock/manual', { method: 'POST', body: payload }), {
      beforeApply: () => {
        ui.manualDirty = false;
        ui.manualBase = '';
      },
      success: 'Ручные значения применены · режим «Ручной»',
    });
  }

  async function switchToManual() {
    if (ui.busy || !ui.snapshot) return;
    if (ui.manualDirty) {
      await submitManual();
      return;
    }
    if (ui.snapshot.mode === 'manual') {
      toast('Ручной режим уже активен', 'info', 2000);
      return;
    }
    await mutate(() => api('/__mock/state', { method: 'POST', body: { mode: 'manual' } }), {
      success: 'Ручной режим: применены значения из ручной формы',
    });
  }

  async function switchToRandom() {
    if (ui.busy || !ui.snapshot) return;
    const wasRandom = ui.snapshot.mode === 'random';
    const wasAuto = wasRandom && ui.snapshot.random.enabled;

    let settings = null;
    if (ui.randomDirty) {
      const candidate = readRandomForm();
      const error = validateRandomPayload(candidate);
      if (error) {
        toast(error, 'error', 6500);
        return;
      }
      settings = candidate;
    }
    if (wasAuto && !settings) {
      toast('Случайный режим уже запущен', 'info', 2000);
      return;
    }

    const body = { mode: 'random', enabled: true, ...(settings || {}) };
    await mutate(() => api('/__mock/state', { method: 'POST', body }), {
      beforeApply: () => {
        ui.randomDirty = false;
        ui.randomBase = '';
      },
      success: () => {
        if (!wasRandom) return 'Случайный режим запущен · asOf = сейчас';
        if (wasAuto) return 'Настройки случайного режима применены';
        return 'Случайный режим возобновлён · asOf = сейчас';
      },
    });
  }

  async function applyRandomSettings({ silent = false } = {}) {
    if (ui.busy || !ui.snapshot) return false;
    const input = readRandomForm();
    const error = validateRandomPayload(input);
    if (error) {
      toast(error, 'error', 6500);
      return false;
    }
    const snap = await mutate(() => api('/__mock/state', { method: 'POST', body: input }), {
      beforeApply: () => {
        ui.randomDirty = false;
        ui.randomBase = '';
      },
      success: silent ? null : (result) => (result.mode === 'random' && result.random.enabled
        ? `Настройки применены · тик каждые ${result.random.intervalSec} с`
        : 'Настройки сохранены · случайный режим выключен'),
    });
    return Boolean(snap);
  }

  async function chooseSpeed(speed) {
    if (ui.busy || !ui.snapshot) return;
    $('random-interval').value = String(speed);
    ui.randomDirty = true;
    updateRandomDirtyHint();
    const candidate = readRandomForm();
    const error = validateRandomPayload(candidate);
    if (error) {
      toast(error, 'error', 6500);
      return;
    }
    await mutate(() => api('/__mock/state', { method: 'POST', body: candidate }), {
      beforeApply: () => {
        ui.randomDirty = false;
        ui.randomBase = '';
      },
      success: (result) => (result.mode === 'random' && result.random.enabled
        ? `Скорость: ${speed} с · таймер перезапущен`
        : `Скорость: ${speed} с · настройка сохранена`),
    });
  }

  async function regenerateNow() {
    if (ui.busy || !ui.snapshot) return;
    if (ui.randomDirty) {
      const ok = await applyRandomSettings({ silent: true });
      if (!ok) return;
    }
    const wasManual = ui.snapshot.mode === 'manual';
    await mutate(() => api('/__mock/random/tick', { method: 'POST' }), {
      success: () => (wasManual
        ? 'Случайный режим запущен · значения перегенерированы, asOf = сейчас'
        : 'Значения перегенерированы · asOf = сейчас'),
    });
  }

  async function onToggleAuto() {
    if (ui.busy || !ui.snapshot) return;
    const want = $('random-toggle').checked;

    if (!want) {
      const snap = await mutate(() => api('/__mock/state', { method: 'POST', body: { enabled: false } }), {
        success: 'Автообновление приостановлено — значения заморожены',
      });
      if (!snap) updateRandomToggleUi(ui.snapshot);
      return;
    }

    const wasManual = ui.snapshot.mode === 'manual';
    const wasPaused = ui.snapshot.mode === 'random' && !ui.snapshot.random.enabled;
    let settings = null;
    if (ui.randomDirty) {
      const candidate = readRandomForm();
      const error = validateRandomPayload(candidate);
      if (error) {
        updateRandomToggleUi(ui.snapshot);
        toast(error, 'error', 6500);
        return;
      }
      settings = candidate;
    }
    const body = { mode: 'random', enabled: true, ...(settings || {}) };
    const snap = await mutate(() => api('/__mock/state', { method: 'POST', body }), {
      beforeApply: () => {
        ui.randomDirty = false;
        ui.randomBase = '';
      },
      success: () => {
        if (wasManual) return 'Случайный режим запущен · asOf = сейчас';
        if (wasPaused) return 'Автообновление возобновлено · значения обновлены';
        return 'Автообновление включено';
      },
    });
    if (!snap) updateRandomToggleUi(ui.snapshot);
  }

  async function applyPreset(name) {
    if (ui.busy || !ui.snapshot) return;
    const preset = (ui.snapshot.presets || []).find((item) => item.id === name);
    await mutate(() => api('/__mock/preset', { method: 'POST', body: { name } }), {
      beforeApply: () => {
        ui.manualDirty = false;
        ui.manualBase = '';
      },
      success: () => `Пресет «${preset ? preset.label : name}» применён · ручной режим · asOf = сейчас`,
    });
  }

  async function applyFaults() {
    if (ui.busy || !ui.snapshot) return;
    const raw = $('fault-delay').value.trim();
    const delayMs = raw === '' ? NaN : Number(raw);
    if (!Number.isInteger(delayMs) || delayMs < 0 || delayMs > 10000) {
      toast('Задержка: целое число миллисекунд от 0 до 10000', 'error', 6000);
      return;
    }
    const error503 = $('fault-error503').checked;
    await mutate(() => api('/__mock/state', { method: 'POST', body: { delayMs, error503 } }), {
      beforeApply: () => {
        ui.faultsDirty = false;
        ui.faultsBase = '';
      },
      success: (result) => {
        const parts = [];
        if (result.faults.error503) parts.push('503 включён');
        if (result.faults.delayMs > 0) parts.push(`задержка ${result.faults.delayMs} мс`);
        return parts.length > 0 ? `Инъекция сбоев: ${parts.join(' · ')}` : 'Инъекция сбоев выключена';
      },
    });
  }

  async function resetDefaults() {
    if (ui.busy || !ui.snapshot) return;
    await mutate(() => api('/__mock/reset', { method: 'POST' }), {
      beforeApply: () => {
        ui.manualDirty = false;
        ui.randomDirty = false;
        ui.faultsDirty = false;
        ui.manualBase = '';
        ui.randomBase = '';
        ui.faultsBase = '';
      },
      success: 'Состояние сброшено к дефолтам: ручной режим, значения из mappings/threats.json, тарифы 80/120/240',
    });
  }

  // ---------------------------------------------------------- быстрые действия

  function setManualAsOf(iso, message) {
    $('manual-asof').value = iso;
    ui.manualDirty = true;
    updateManualDirtyHint();
    updateAsOfHint();
    if (message) toast(message, 'info', 3200);
  }

  function copyCurrentToForm() {
    if (!ui.snapshot) return;
    const current = ui.snapshot.current;
    $('manual-asof').value = current.asOf;
    const byName = new Map(current.segments.map((segment) => [segment.segment, segment]));
    for (const row of $('manual-segments').querySelectorAll('.manual-row')) {
      const segment = byName.get(row.dataset.segment);
      if (!segment) continue;
      const select = row.querySelector('.level-select');
      if (select) select.value = String(segment.threatLevel);
      row.dataset.level = String(segment.threatLevel);
      const threatsInput = row.querySelector('.threats-input');
      if (threatsInput) threatsInput.value = (segment.threats || []).join(', ');
    }
    for (const input of $('manual-tolls').querySelectorAll('input[data-gate]')) {
      const amount = current.tolls[input.dataset.gate];
      if (typeof amount === 'number') input.value = String(amount);
    }
    ui.manualDirty = true;
    updateManualDirtyHint();
    updateAsOfHint();
    applyManualFilter();
    toast('Текущие значения скопированы в форму — нажмите «Применить»', 'info', 3200);
  }

  // ------------------------------------------------------------- события

  function wireEvents() {
    $('manual-form').addEventListener('submit', (event) => {
      event.preventDefault();
      submitManual();
    });
    $('manual-form').addEventListener('input', onManualFieldEvent);
    $('manual-form').addEventListener('change', onManualFieldEvent);

    $('mode-manual').addEventListener('click', switchToManual);
    $('mode-random').addEventListener('click', switchToRandom);

    $('preset-buttons').addEventListener('click', (event) => {
      const button = event.target.closest('[data-preset]');
      if (button) applyPreset(button.dataset.preset);
    });

    $('apply-random').addEventListener('click', () => applyRandomSettings());
    $('regenerate-now').addEventListener('click', regenerateNow);
    document.querySelectorAll('.speed-btn').forEach((button) => {
      button.addEventListener('click', () => chooseSpeed(Number(button.dataset.speed)));
    });
    for (const id of ['random-interval', 'random-level-min', 'random-level-max', 'random-toll-min', 'random-toll-max']) {
      $(id).addEventListener('input', markRandomDirty);
      $(id).addEventListener('change', markRandomDirty);
    }
    $('random-toggle').addEventListener('change', onToggleAuto);

    $('fault-error503').addEventListener('change', markFaultsDirty);
    $('fault-delay').addEventListener('input', markFaultsDirty);
    $('apply-faults').addEventListener('click', applyFaults);

    $('reset-defaults').addEventListener('click', resetDefaults);

    $('asof-now').addEventListener('click', () => setManualAsOf(new Date().toISOString(), 'asOf = сейчас (UTC). Нажмите «Применить».'));
    $('asof-stale').addEventListener('click', () => setManualAsOf(
      new Date(Date.now() - 25 * 3600 * 1000).toISOString(),
      'asOf = сейчас − 25 ч. После «Применить» риск станет STALE, тарифы NCR — Н/Д.',
    ));
    $('manual-copy-current').addEventListener('click', copyCurrentToForm);

    $('current-filter').addEventListener('input', () => {
      if (ui.snapshot) renderCurrentSegments(ui.snapshot, new Set());
    });
    $('manual-filter').addEventListener('input', applyManualFilter);

    document.addEventListener('visibilitychange', () => {
      if (!document.hidden) poll();
    });
  }

  function onManualFieldEvent(event) {
    if (!ui.snapshot || !event.target) return;
    if (event.target.id === 'manual-asof') updateAsOfHint();
    if (event.target.classList.contains('level-select')) {
      const row = event.target.closest('.manual-row');
      if (row) row.dataset.level = event.target.value;
    }
    if (!ui.manualDirty) {
      ui.manualDirty = true;
      updateManualDirtyHint();
    }
  }

  function markRandomDirty() {
    if (!ui.snapshot || ui.randomDirty) return;
    ui.randomDirty = true;
    updateRandomDirtyHint();
  }

  function markFaultsDirty() {
    if (!ui.snapshot || ui.faultsDirty) return;
    ui.faultsDirty = true;
    updateFaultsDirtyHint();
  }

  // ------------------------------------------------------------------ старт

  async function init() {
    wireEvents();
    $('current-empty').textContent = 'Загрузка состояния…';
    $('current-empty').hidden = false;
    await poll();
    pollTimer = setInterval(poll, POLL_MS);
    setInterval(updateCountdown, 200);
    updateCountdown();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }

  // Небольшой отладочный доступ из консоли (не обязателен для работы).
  window.__mockUi = { ui, poll, applySnapshot };
})();
