#!/usr/bin/env node
'use strict';

/**
 * Wasteland Intel + NCR tolls — лёгкий мок внешних сервисов ИС «Караваны».
 *
 * Только stdlib Node.js (>= 20): http, fs, path. Без npm-зависимостей.
 *
 * Публичный контракт (его ждёт backend):
 *   GET /threats?segments=A,B,C  -> { asOf, segments: [{ segment, threatLevel, threats }] }
 *   GET /ncr/tolls/{code}        -> { gateCode, name, amount, currency, asOf }
 *
 * Управление (UI и скрипты):
 *   GET  /__mock/state           -> полный снимок состояния
 *   POST /__mock/state           -> частичное изменение режима/настроек/сбоев
 *   POST /__mock/manual          -> применить ручные значения (asOf, сегменты, тарифы)
 *   POST /__mock/random/tick     -> случайная генерация прямо сейчас
 *   POST /__mock/preset          -> применить пресет (calm|tense|storm|chaos)
 *   POST /__mock/reset           -> сброс к дефолтам из mappings/threats.json
 *   GET  /health                 -> проверка живости
 *   GET  /                       -> UI (public/index.html)
 *
 * Дефолты сегментов читаются из mappings/threats.json (WireMock-формат) при старте
 * и перечитываются при каждом запросе: новые сегменты, добавленные lead'ом в карту,
 * подхватываются без перезапуска. Для сегмента, которого нет в конфиге, отдаётся
 * детерминированный дефолт { threatLevel: 2, threats: ["RAIDERS"] }.
 */

const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');

const VERSION = '1.0.0';

const PORT = parsePort(process.env.PORT, 8080);
const HOST = process.env.HOST || '0.0.0.0';
const PUBLIC_DIR = path.resolve(process.env.MOCK_PUBLIC_DIR || path.join(__dirname, 'public'));
const MAPPINGS_DIR = path.resolve(process.env.MOCK_MAPPINGS_DIR || path.join(__dirname, 'mappings'));
const STATE_FILE = process.env.MOCK_PERSIST === '0' || process.env.MOCK_STATE_FILE === ''
  ? null
  : path.resolve(process.env.MOCK_STATE_FILE || path.join(__dirname, '.state', 'state.json'));

// ---------------------------------------------------------------------------
// Константы и справочники
// ---------------------------------------------------------------------------

const DEFAULT_AS_OF = '2287-10-21T08:00:00+00:00';
const MAX_AMOUNT = 1_000_000_000;
const MAX_INTERVAL_SEC = 120;
const MAX_DELAY_MS = 10_000;
const MAX_SEGMENTS_PER_REQUEST = 200;
const MAX_THREATS = 20;
const MAX_THREAT_LABEL = 48;
const MAX_AS_OF_LENGTH = 64;
const MAX_BODY_BYTES = 1024 * 1024;

/** Детерминированный ответ для сегмента, которого нет ни в state, ни в mappings/threats.json. */
const FALLBACK_SEGMENT = Object.freeze({ threatLevel: 2, threats: Object.freeze(['RAIDERS']) });

/** Встроенная копия текущих mappings/threats.json — используется, только если файл недоступен/битый. */
const BUILTIN_SEGMENTS = Object.freeze([
  { segment: 'GOODSPRINGS-PRIMM', threatLevel: 2, threats: ['RAIDERS'] },
  { segment: 'PRIMM-NIPTON', threatLevel: 4, threats: ['POWDER_GANGERS', 'LEGION'] },
  { segment: 'NIPTON-NOVAC', threatLevel: 3, threats: ['RADIATION', 'DEATHCLAW'] },
  { segment: 'NOVAC-NEW_VEGAS', threatLevel: 1, threats: ['RAIDERS'] },
]);

const GATES = Object.freeze([
  Object.freeze({ code: 'MOJAVE_OUTPOST', name: 'Mojave Outpost', defaultAmount: 80 }),
  Object.freeze({ code: 'CAMP_SEARCHLIGHT', name: 'Camp Searchlight', defaultAmount: 120 }),
  Object.freeze({ code: 'HOOVER_DAM', name: 'Hoover Dam', defaultAmount: 240 }),
]);

const GATE_CODES = new Set(GATES.map((gate) => gate.code));

const DEFAULT_RANDOM = Object.freeze({
  enabled: true,
  intervalSec: 5,
  levelMin: 0,
  levelMax: 5,
  tollMin: 20,
  tollMax: 400,
});

const DEFAULT_FAULTS = Object.freeze({ delayMs: 0, error503: false });

const RANDOM_FIELDS = ['enabled', 'intervalSec', 'levelMin', 'levelMax', 'tollMin', 'tollMax'];
const FAULT_FIELDS = ['delayMs', 'error503'];

/** Пресеты: применяются мгновенно (ручной режим, asOf = сейчас). */
const PRESETS = Object.freeze({
  calm: Object.freeze({
    label: 'Спокойно',
    hint: 'уровни 0–1 · 40/60/120',
    levels: [1, 1, 0, 1],
    threats: [['RAIDERS'], ['SCAVENGERS'], ['RADROACHES'], ['RAIDERS']],
    tolls: { MOJAVE_OUTPOST: 40, CAMP_SEARCHLIGHT: 60, HOOVER_DAM: 120 },
  }),
  tense: Object.freeze({
    label: 'Напряжённо',
    hint: 'уровни 2–3 · 80/120/240',
    levels: [2, 3, 2, 3],
    threats: [['RAIDERS'], ['RADIATION', 'FIENDS'], ['RAIDERS'], ['CAZADORES']],
    tolls: { MOJAVE_OUTPOST: 80, CAMP_SEARCHLIGHT: 120, HOOVER_DAM: 240 },
  }),
  storm: Object.freeze({
    label: 'Шторм',
    hint: 'уровни 3–4 · 160/240/480',
    levels: [3, 4, 4, 3],
    threats: [['RAIDERS', 'GHOULS'], ['LEGION', 'RADIATION'], ['DEATHCLAW', 'RADIATION'], ['FIENDS', 'CAZADORES']],
    tolls: { MOJAVE_OUTPOST: 160, CAMP_SEARCHLIGHT: 240, HOOVER_DAM: 480 },
  }),
  chaos: Object.freeze({
    label: 'Хаос',
    hint: 'уровни 4–5 · 400/600/1000',
    levels: [5, 5, 5, 4],
    threats: [
      ['LEGION', 'SUPER_MUTANTS'],
      ['LEGION', 'POWDER_GANGERS', 'DEATHCLAW'],
      ['LEGION', 'RADIATION', 'DEATHCLAW'],
      ['RAIDERS', 'FIENDS'],
    ],
    tolls: { MOJAVE_OUTPOST: 400, CAMP_SEARCHLIGHT: 600, HOOVER_DAM: 1000 },
  }),
});

const PRESET_ALIASES = new Map([
  ['calm', 'calm'], ['спокойно', 'calm'],
  ['tense', 'tense'], ['напряжённо', 'tense'], ['напряженно', 'tense'],
  ['storm', 'storm'], ['шторм', 'storm'],
  ['chaos', 'chaos'], ['хаос', 'chaos'],
]);

/** Пулы случайных угроз: уровень 0–1 -> low, 2–3 -> mid, 4–5 -> high. */
const THREAT_POOLS = Object.freeze({
  low: Object.freeze(['RAIDERS', 'SCAVENGERS', 'RADROACHES', 'GHOULS']),
  mid: Object.freeze(['RAIDERS', 'FIENDS', 'RADIATION', 'DEATHCLAW', 'CAZADORES', 'GHOULS']),
  high: Object.freeze(['POWDER_GANGERS', 'LEGION', 'SUPER_MUTANTS', 'DEATHCLAW', 'CAZADORES', 'FIENDS', 'RADIATION']),
});

// ---------------------------------------------------------------------------
// Мелкие утилиты
// ---------------------------------------------------------------------------

function parsePort(raw, fallback) {
  if (raw === undefined || raw === null || String(raw).trim() === '') return fallback;
  const value = Number(raw);
  return Number.isInteger(value) && value >= 0 && value <= 65535 ? value : fallback;
}

function nowIso() {
  return new Date().toISOString();
}

function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function cloneSegment(segment) {
  return { segment: segment.segment, threatLevel: segment.threatLevel, threats: [...segment.threats] };
}

function cloneSegments(segments) {
  return segments.map(cloneSegment);
}

function cloneValues(values) {
  return { asOf: values.asOf, segments: cloneSegments(values.segments), tolls: { ...values.tolls } };
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function toFiniteNumber(value) {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim() !== '') {
    const n = Number(value);
    if (Number.isFinite(n)) return n;
  }
  return null;
}

/** 0..5 целое или null. Принимает число/числовую строку. */
function toLevel(value) {
  const n = toFiniteNumber(value);
  if (n === null || !Number.isInteger(n) || n < 0 || n > 5) return null;
  return n;
}

function isIntInRange(value, min, max) {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max;
}

const ISO_OFFSET_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?(?:Z|[+-]\d{2}:?\d{2})$/;

/** ISO-8601 с явным offset (Z или ±HH:MM). */
function isValidAsOf(value) {
  if (typeof value !== 'string') return false;
  const text = value.trim();
  if (text.length === 0 || text.length > MAX_AS_OF_LENGTH) return false;
  if (!ISO_OFFSET_RE.test(text)) return false;
  return Number.isFinite(Date.parse(text));
}

function isValidAmount(value) {
  if (typeof value !== 'number' || !Number.isFinite(value)) return false;
  if (value < 0 || value > MAX_AMOUNT) return false;
  const cents = value * 100;
  return Math.abs(cents - Math.round(cents)) <= 1e-6;
}

function roundAmount(value) {
  return Math.round(value * 100) / 100;
}

function isValidIsoTimestamp(value) {
  return typeof value === 'string' && Number.isFinite(Date.parse(value));
}

/** Нормализация метки угрозы: trim, верхний регистр, пробелы -> «_». null — невалидна. */
function normalizeThreatLabel(value) {
  if (typeof value !== 'string') return null;
  const label = value.trim().replace(/\s+/g, '_').toUpperCase();
  if (label.length === 0 || label.length > MAX_THREAT_LABEL) return null;
  if (/[",\\\u0000-\u001f\u007f]/.test(label)) return null;
  return label;
}

/** Нормализует массив меток; невалидные/пустые отбрасываются, дубликаты убираются. */
function normalizeThreatList(value) {
  if (!Array.isArray(value)) return [];
  const result = [];
  const seen = new Set();
  for (const item of value) {
    const label = normalizeThreatLabel(item);
    if (!label || seen.has(label)) continue;
    seen.add(label);
    result.push(label);
    if (result.length >= MAX_THREATS) break;
  }
  return result;
}

// ---------------------------------------------------------------------------
// Чтение mappings/threats.json (WireMock-формат)
// ---------------------------------------------------------------------------

function builtinMapping() {
  return { asOf: DEFAULT_AS_OF, segments: BUILTIN_SEGMENTS.map(cloneSegment) };
}

/** Достаёт {asOf, segments} из WireMock-мэппинга (или plain-объекта / массива мэппингов). */
function extractThreatPayload(raw) {
  if (Array.isArray(raw)) {
    for (const item of raw) {
      const payload = extractThreatPayload(item);
      if (payload) return payload;
    }
    return null;
  }
  if (!isPlainObject(raw)) return null;
  if (Array.isArray(raw.segments)) return raw;
  if (isPlainObject(raw.response)) {
    let body = raw.response.jsonBody;
    if (body === undefined) body = raw.response.body;
    if (typeof body === 'string') {
      try {
        body = JSON.parse(body);
      } catch {
        return null;
      }
    }
    if (isPlainObject(body) && Array.isArray(body.segments)) return body;
  }
  return null;
}

function normalizeMapping(payload) {
  const segments = [];
  const seen = new Set();
  for (const item of payload.segments) {
    if (!isPlainObject(item)) continue;
    const key = typeof item.segment === 'string' ? item.segment.trim() : '';
    if (!key || seen.has(key)) continue;
    const level = toLevel(item.threatLevel);
    const threats = normalizeThreatList(item.threats);
    if (level === null || threats.length === 0) continue;
    seen.add(key);
    segments.push({ segment: key, threatLevel: level, threats });
  }
  if (segments.length === 0) throw new Error('в jsonBody нет ни одного корректного сегмента');
  return {
    asOf: isValidAsOf(payload.asOf) ? payload.asOf.trim() : DEFAULT_AS_OF,
    segments,
  };
}

let lastGoodMapping = null;
let lastMappingWarning = null;

/**
 * Читает mappings/threats.json прямо сейчас (без кэша — файл маленький).
 * При ошибке возвращает последнюю удачную конфигурацию, иначе встроенный дефолт.
 */
function readThreatMapping() {
  const file = path.join(MAPPINGS_DIR, 'threats.json');
  try {
    const raw = JSON.parse(fs.readFileSync(file, 'utf8'));
    const payload = extractThreatPayload(raw);
    if (!payload) throw new Error('не найден jsonBody.segments');
    const mapping = normalizeMapping(payload);
    lastGoodMapping = mapping;
    lastMappingWarning = null;
    return mapping;
  } catch (error) {
    const message = `[mock-intel] mappings/threats.json не прочитан (${error.message}); используется `
      + `${lastGoodMapping ? 'последняя удачная конфигурация' : 'встроенный дефолт'}`;
    if (lastMappingWarning !== message) {
      console.warn(message);
      lastMappingWarning = message;
    }
    if (!lastGoodMapping) lastGoodMapping = builtinMapping();
    return lastGoodMapping;
  }
}

// ---------------------------------------------------------------------------
// Состояние: manual / random
// ---------------------------------------------------------------------------

/** @type {null | {version:number, mode:'manual'|'random', manual:object, current:object, random:object, faults:object}} */
let state = null;

/** Таймер случайного режима (один setTimeout, перепланируется после каждого тика). */
let tickTimer = null;
/** Момент следующего тика (epoch ms) или null. */
let nextTickAt = null;

function defaultValuesFromMapping(mapping) {
  return {
    asOf: mapping.asOf,
    segments: mapping.segments.map(cloneSegment),
    tolls: Object.fromEntries(GATES.map((gate) => [gate.code, gate.defaultAmount])),
  };
}

function buildDefaultState(mapping) {
  const base = defaultValuesFromMapping(mapping);
  const stamp = nowIso();
  return {
    version: 1,
    mode: 'manual',
    manual: cloneValues(base),
    current: { ...cloneValues(base), updatedAt: stamp, source: 'default' },
    random: { ...DEFAULT_RANDOM },
    faults: { ...DEFAULT_FAULTS },
  };
}

/** Мягко приводит произвольный объект значений (state.manual / state.current) к валидному виду. */
function coerceValues(raw, base) {
  const out = cloneValues(base);
  if (!isPlainObject(raw)) return out;
  if (isValidAsOf(raw.asOf)) out.asOf = raw.asOf.trim();
  if (Array.isArray(raw.segments)) {
    const byName = new Map(out.segments.map((segment) => [segment.segment, segment]));
    for (const item of raw.segments) {
      if (!isPlainObject(item) || typeof item.segment !== 'string') continue;
      const key = item.segment.trim();
      const level = toLevel(item.threatLevel);
      const threats = normalizeThreatList(item.threats);
      if (!key || level === null || threats.length === 0) continue;
      if (byName.has(key)) {
        byName.get(key).threatLevel = level;
        byName.get(key).threats = threats;
      } else {
        const segment = { segment: key, threatLevel: level, threats };
        out.segments.push(segment);
        byName.set(key, segment);
      }
    }
  }
  if (isPlainObject(raw.tolls)) {
    for (const gate of GATES) {
      if (isValidAmount(raw.tolls[gate.code])) out.tolls[gate.code] = roundAmount(raw.tolls[gate.code]);
    }
  }
  return out;
}

/** Восстанавливает состояние из файла, отбрасывая испорченные поля (а не падая). */
function coerceState(raw, mapping) {
  const defaults = buildDefaultState(mapping);
  if (!isPlainObject(raw)) return defaults;

  const manual = coerceValues(raw.manual, defaults.manual);
  const current = coerceValues(raw.current, manual);
  const random = { ...defaults.random };
  if (isPlainObject(raw.random)) {
    if (typeof raw.random.enabled === 'boolean') random.enabled = raw.random.enabled;
    if (isIntInRange(raw.random.intervalSec, 1, MAX_INTERVAL_SEC)) random.intervalSec = raw.random.intervalSec;
    if (isIntInRange(raw.random.levelMin, 0, 5)) random.levelMin = raw.random.levelMin;
    if (isIntInRange(raw.random.levelMax, 0, 5)) random.levelMax = raw.random.levelMax;
    if (isValidAmount(raw.random.tollMin)) random.tollMin = roundAmount(raw.random.tollMin);
    if (isValidAmount(raw.random.tollMax)) random.tollMax = roundAmount(raw.random.tollMax);
    if (random.levelMin > random.levelMax) {
      random.levelMin = defaults.random.levelMin;
      random.levelMax = defaults.random.levelMax;
    }
    if (random.tollMin > random.tollMax) {
      random.tollMin = defaults.random.tollMin;
      random.tollMax = defaults.random.tollMax;
    }
  }

  const faults = { ...defaults.faults };
  if (isPlainObject(raw.faults)) {
    if (isIntInRange(raw.faults.delayMs, 0, MAX_DELAY_MS)) faults.delayMs = raw.faults.delayMs;
    if (typeof raw.faults.error503 === 'boolean') faults.error503 = raw.faults.error503;
  }

  const sources = new Set(['manual', 'random', 'preset', 'default']);
  const mode = raw.mode === 'random' ? 'random' : 'manual';
  const source = isPlainObject(raw.current) && sources.has(raw.current.source)
    ? raw.current.source
    : (mode === 'random' ? 'random' : 'manual');

  return {
    version: 1,
    mode,
    manual,
    current: {
      ...current,
      updatedAt: isPlainObject(raw.current) && isValidIsoTimestamp(raw.current.updatedAt)
        ? raw.current.updatedAt
        : nowIso(),
      source,
    },
    random,
    faults,
  };
}

function stateForDisk() {
  return {
    version: 1,
    mode: state.mode,
    manual: cloneValues(state.manual),
    current: { ...cloneValues(state.current), updatedAt: state.current.updatedAt, source: state.current.source },
    random: { ...state.random },
    faults: { ...state.faults },
  };
}

let lastPersistWarning = null;

function persistState() {
  if (!STATE_FILE) return;
  try {
    fs.mkdirSync(path.dirname(STATE_FILE), { recursive: true });
    const tempFile = `${STATE_FILE}.${process.pid}.tmp`;
    fs.writeFileSync(tempFile, `${JSON.stringify(stateForDisk(), null, 2)}\n`, 'utf8');
    fs.renameSync(tempFile, STATE_FILE);
    lastPersistWarning = null;
  } catch (error) {
    const message = `[mock-intel] не удалось сохранить состояние в ${STATE_FILE}: ${error.message}`;
    if (lastPersistWarning !== message) {
      console.warn(message);
      lastPersistWarning = message;
    }
  }
}

function loadOrInitState() {
  const mapping = readThreatMapping();
  let raw = null;
  if (STATE_FILE) {
    try {
      raw = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8'));
      console.log(`[mock-intel] состояние восстановлено из ${STATE_FILE}`);
    } catch (error) {
      if (error.code !== 'ENOENT') {
        console.warn(`[mock-intel] файл состояния ${STATE_FILE} не прочитан (${error.message}); используются дефолты`);
      }
    }
  }
  state = raw ? coerceState(raw, mapping) : buildDefaultState(mapping);
  const changed = syncMappingSegments(mapping);
  if (!raw || changed) persistState();
}

/**
 * Добавляет в manual/current сегменты, появившиеся в mappings/threats.json после старта.
 * Возвращает true, если состояние изменилось.
 */
function syncMappingSegments(mapping = readThreatMapping()) {
  let changed = false;
  for (const mapped of mapping.segments) {
    if (!state.manual.segments.some((segment) => segment.segment === mapped.segment)) {
      state.manual.segments.push(cloneSegment(mapped));
      changed = true;
    }
    if (!state.current.segments.some((segment) => segment.segment === mapped.segment)) {
      state.current.segments.push(cloneSegment(mapped));
      changed = true;
    }
  }
  return changed;
}

// ---------------------------------------------------------------------------
// Случайная генерация
// ---------------------------------------------------------------------------

function shuffle(list) {
  const copy = [...list];
  for (let i = copy.length - 1; i > 0; i -= 1) {
    const j = Math.floor(Math.random() * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}

function sameThreatSet(left, right) {
  if (!Array.isArray(right) || left.length !== right.length) return false;
  return [...left].sort().join('|') === [...right].sort().join('|');
}

function poolForLevel(level) {
  if (level <= 1) return THREAT_POOLS.low;
  if (level <= 3) return THREAT_POOLS.mid;
  return THREAT_POOLS.high;
}

/** Уровень в диапазоне [min, max], по возможности отличный от предыдущего. */
function randomLevel(min, max, previous) {
  if (min === max) return min;
  if (Number.isInteger(previous) && previous >= min && previous <= max) {
    // Равномерно по всем значениям диапазона, кроме предыдущего:
    // берём число из [min, max - 1] и сдвигаем на 1, если оно не меньше previous.
    const candidate = min + Math.floor(Math.random() * (max - min));
    return candidate >= previous ? candidate + 1 : candidate;
  }
  return min + Math.floor(Math.random() * (max - min + 1));
}

/** Непустой список угроз для уровня, по возможности отличный от предыдущего. */
function randomThreats(level, previous) {
  const pool = poolForLevel(level);
  let count;
  if (level <= 1) count = 1;
  else if (level <= 3) count = 1 + Math.floor(Math.random() * 2);
  else if (level === 4) count = 2;
  else count = 2 + Math.floor(Math.random() * 2);
  count = Math.max(1, Math.min(count, pool.length));

  for (let attempt = 0; attempt < 25; attempt += 1) {
    const chosen = shuffle(pool).slice(0, count);
    if (!sameThreatSet(chosen, previous)) return chosen;
  }
  return shuffle(pool).slice(0, count);
}

/** Сумма в диапазоне [min, max] с копейками (≤2 знаков), по возможности отличная от предыдущей. */
function randomAmount(min, max, previous) {
  const minCents = Math.round(min * 100);
  const maxCents = Math.round(max * 100);
  if (maxCents <= minCents) return minCents / 100;
  let cents = minCents + Math.floor(Math.random() * (maxCents - minCents + 1));
  if (previous !== undefined && previous !== null && Math.round(previous * 100) === cents) {
    cents = cents === maxCents ? minCents : cents + 1;
  }
  return cents / 100;
}

/** Генерирует новый current (asOf = now) по текущим настройкам random. Таймер не трогает. */
function generateRandomNow() {
  syncMappingSegments();
  const now = nowIso();
  const segments = state.current.segments.map((segment) => {
    const level = randomLevel(state.random.levelMin, state.random.levelMax, segment.threatLevel);
    return { segment: segment.segment, threatLevel: level, threats: randomThreats(level, segment.threats) };
  });
  const tolls = {};
  for (const gate of GATES) {
    tolls[gate.code] = randomAmount(state.random.tollMin, state.random.tollMax, state.current.tolls[gate.code]);
  }
  state.current = { asOf: now, segments, tolls, updatedAt: now, source: 'random' };
  return state.current;
}

function clearTickTimer() {
  if (tickTimer) {
    clearTimeout(tickTimer);
    tickTimer = null;
  }
  nextTickAt = null;
}

/** (Пере)планирует следующий случайный тик через random.intervalSec секунд. */
function scheduleTick() {
  clearTickTimer();
  if (state.mode !== 'random' || !state.random.enabled) return;
  const delayMs = state.random.intervalSec * 1000;
  nextTickAt = Date.now() + delayMs;
  tickTimer = setTimeout(() => {
    tickTimer = null;
    nextTickAt = null;
    if (state.mode !== 'random' || !state.random.enabled) return;
    syncMappingSegments();
    generateRandomNow();
    persistState();
    scheduleTick();
  }, delayMs);
  if (typeof tickTimer.unref === 'function') tickTimer.unref();
}

// ---------------------------------------------------------------------------
// Валидация и изменение состояния
// ---------------------------------------------------------------------------

/**
 * Применяет POST /__mock/state.
 * Возвращает {ok:true, snapshot} либо {ok:false, status, error}.
 */
function applyStatePatch(body) {
  if (!isPlainObject(body)) return { ok: false, status: 400, error: 'Ожидается JSON-объект' };

  const errors = [];
  const allowed = new Set(['mode', 'random', 'faults', ...RANDOM_FIELDS, ...FAULT_FIELDS]);
  const unknownTop = Object.keys(body).filter((key) => !allowed.has(key));
  if (unknownTop.length > 0) errors.push(`Неизвестные поля: ${unknownTop.join(', ')}`);

  let targetMode = state.mode;
  if (body.mode !== undefined) {
    if (body.mode === 'manual' || body.mode === 'random') targetMode = body.mode;
    else errors.push('mode: допустимо "manual" или "random"');
  }

  const randomPatch = {};
  if (body.random !== undefined) {
    if (!isPlainObject(body.random)) {
      errors.push('random: ожидается объект');
    } else {
      for (const [key, value] of Object.entries(body.random)) {
        if (RANDOM_FIELDS.includes(key)) randomPatch[key] = value;
        else errors.push(`random.${key}: неизвестное поле`);
      }
    }
  }
  for (const key of RANDOM_FIELDS) {
    if (body[key] !== undefined) randomPatch[key] = body[key];
  }

  const faultsPatch = {};
  if (body.faults !== undefined) {
    if (!isPlainObject(body.faults)) {
      errors.push('faults: ожидается объект');
    } else {
      for (const [key, value] of Object.entries(body.faults)) {
        if (FAULT_FIELDS.includes(key)) faultsPatch[key] = value;
        else errors.push(`faults.${key}: неизвестное поле`);
      }
    }
  }
  for (const key of FAULT_FIELDS) {
    if (body[key] !== undefined) faultsPatch[key] = body[key];
  }

  const nextRandom = { ...state.random };
  if ('enabled' in randomPatch) {
    if (typeof randomPatch.enabled === 'boolean') nextRandom.enabled = randomPatch.enabled;
    else errors.push('enabled: ожидается boolean');
  }
  if ('intervalSec' in randomPatch) {
    const value = toFiniteNumber(randomPatch.intervalSec);
    if (value !== null && Number.isInteger(value) && value >= 1 && value <= MAX_INTERVAL_SEC) nextRandom.intervalSec = value;
    else errors.push(`intervalSec: целое число от 1 до ${MAX_INTERVAL_SEC}`);
  }
  for (const key of ['levelMin', 'levelMax']) {
    if (key in randomPatch) {
      const value = toLevel(randomPatch[key]);
      if (value !== null) nextRandom[key] = value;
      else errors.push(`${key}: целое число от 0 до 5`);
    }
  }
  for (const key of ['tollMin', 'tollMax']) {
    if (key in randomPatch) {
      const value = toFiniteNumber(randomPatch[key]);
      if (value !== null && isValidAmount(value)) nextRandom[key] = roundAmount(value);
      else errors.push(`${key}: число от 0 до ${MAX_AMOUNT}, не более 2 знаков после запятой`);
    }
  }
  if (nextRandom.levelMin > nextRandom.levelMax) {
    errors.push('levelMin не может быть больше levelMax');
  }
  if (nextRandom.tollMin > nextRandom.tollMax) {
    errors.push('tollMin не может быть больше tollMax');
  }

  const nextFaults = { ...state.faults };
  if ('delayMs' in faultsPatch) {
    const value = toFiniteNumber(faultsPatch.delayMs);
    if (value !== null && Number.isInteger(value) && value >= 0 && value <= MAX_DELAY_MS) nextFaults.delayMs = value;
    else errors.push(`delayMs: целое число от 0 до ${MAX_DELAY_MS}`);
  }
  if ('error503' in faultsPatch) {
    if (typeof faultsPatch.error503 === 'boolean') nextFaults.error503 = faultsPatch.error503;
    else errors.push('error503: ожидается boolean');
  }

  if (errors.length > 0) return { ok: false, status: 400, error: errors.join('; '), errors };

  const previousMode = state.mode;
  const previousEnabled = state.random.enabled;
  const previousInterval = state.random.intervalSec;
  state.random = nextRandom;
  state.faults = nextFaults;

  if (targetMode === 'manual') {
    if (previousMode !== 'manual') {
      // Возврат в ручной режим: применяем сохранённый ручной черновик (state.manual).
      state.current = { ...cloneValues(state.manual), updatedAt: nowIso(), source: 'manual' };
    }
    state.mode = 'manual';
    clearTickTimer();
  } else {
    state.mode = 'random';
    if (previousMode !== 'random') {
      if (state.random.enabled) {
        generateRandomNow();
        scheduleTick();
      } else {
        clearTickTimer();
      }
    } else if (!previousEnabled && state.random.enabled) {
      generateRandomNow();
      scheduleTick();
    } else if (previousEnabled && !state.random.enabled) {
      clearTickTimer();
    } else if (state.random.enabled) {
      if (previousInterval !== state.random.intervalSec) scheduleTick();
      else if (nextTickAt === null) scheduleTick();
    } else {
      clearTickTimer();
    }
  }

  persistState();
  return { ok: true, snapshot: buildSnapshot() };
}

/** POST /__mock/manual: валидирует ручные значения, сохраняет черновик и применяет (режим manual). */
function applyManual(body) {
  if (!isPlainObject(body)) return { ok: false, status: 400, error: 'Ожидается JSON-объект' };
  const allowed = new Set(['asOf', 'segments', 'tolls']);
  const unknown = Object.keys(body).filter((key) => !allowed.has(key));
  if (unknown.length > 0) return { ok: false, status: 400, error: `Неизвестные поля: ${unknown.join(', ')}` };
  if (body.asOf === undefined && body.segments === undefined && body.tolls === undefined) {
    return { ok: false, status: 400, error: 'Пустое тело: укажите asOf, segments и/или tolls' };
  }

  const errors = [];
  const next = cloneValues(state.manual);

  if (body.asOf !== undefined) {
    if (isValidAsOf(body.asOf)) next.asOf = body.asOf.trim();
    else errors.push('asOf: ожидается ISO-8601 с offset, например 2287-10-21T08:00:00+00:00');
  }

  if (body.segments !== undefined) {
    if (!Array.isArray(body.segments)) {
      errors.push('segments: ожидается массив { segment, threatLevel, threats }');
    } else {
      const byName = new Map(next.segments.map((segment) => [segment.segment, segment]));
      const seen = new Set();
      body.segments.forEach((item, index) => {
        const prefix = `segments[${index}]`;
        if (!isPlainObject(item)) {
          errors.push(`${prefix}: ожидается объект`);
          return;
        }
        const name = typeof item.segment === 'string' ? item.segment.trim() : '';
        if (!name) {
          errors.push(`${prefix}.segment: обязательное поле`);
          return;
        }
        if (seen.has(name)) {
          errors.push(`${prefix}: сегмент ${name} указан дважды`);
          return;
        }
        seen.add(name);
        const target = byName.get(name);
        if (!target) {
          errors.push(`${prefix}.segment: неизвестный сегмент ${name}`);
          return;
        }
        if (item.threatLevel !== undefined) {
          const level = toLevel(item.threatLevel);
          if (level === null) errors.push(`${prefix}.threatLevel: целое число от 0 до 5`);
          else target.threatLevel = level;
        }
        if (item.threats !== undefined) {
          let rawThreats = item.threats;
          if (typeof rawThreats === 'string') rawThreats = rawThreats.split(',');
          if (!Array.isArray(rawThreats) || rawThreats.length === 0) {
            errors.push(`${prefix}.threats: нужен непустой массив угроз`);
            return;
          }
          let bad = false;
          for (const rawLabel of rawThreats) {
            if (typeof rawLabel !== 'string' || normalizeThreatLabel(rawLabel) === null) {
              bad = true;
              break;
            }
          }
          if (bad) {
            errors.push(`${prefix}.threats: метка угрозы должна быть непустой строкой до ${MAX_THREAT_LABEL} символов`);
            return;
          }
          const threats = normalizeThreatList(rawThreats);
          if (threats.length === 0) errors.push(`${prefix}.threats: укажите хотя бы одну угрозу`);
          else if (threats.length < rawThreats.length) errors.push(`${prefix}.threats: есть пустые или повторяющиеся метки`);
          else target.threats = threats;
        }
      });
    }
  }

  if (body.tolls !== undefined) {
    if (!isPlainObject(body.tolls)) {
      errors.push('tolls: ожидается объект { КОД_КПП: сумма }');
    } else {
      for (const [code, rawValue] of Object.entries(body.tolls)) {
        if (!GATE_CODES.has(code)) {
          errors.push(`tolls.${code}: неизвестный код КПП`);
          continue;
        }
        const value = toFiniteNumber(rawValue);
        if (value === null || !isValidAmount(value)) {
          errors.push(`tolls.${code}: сумма от 0 до ${MAX_AMOUNT}, не более 2 знаков после запятой`);
          continue;
        }
        next.tolls[code] = roundAmount(value);
      }
    }
  }

  if (errors.length > 0) return { ok: false, status: 400, error: errors.join('; '), errors };

  state.manual = next;
  state.mode = 'manual';
  state.current = { ...cloneValues(next), updatedAt: nowIso(), source: 'manual' };
  clearTickTimer();
  persistState();
  return { ok: true, snapshot: buildSnapshot() };
}

/** POST /__mock/preset: применить готовый сценарий (ручной режим, asOf = сейчас). */
function applyPreset(body) {
  if (!isPlainObject(body)) return { ok: false, status: 400, error: 'Ожидается JSON-объект' };
  const rawName = body.name !== undefined ? body.name : body.preset;
  if (typeof rawName !== 'string' || rawName.trim() === '') {
    return { ok: false, status: 400, error: `Укажите name: ${Object.keys(PRESETS).join(' | ')}` };
  }
  const name = PRESET_ALIASES.get(rawName.trim().toLowerCase());
  if (!name) {
    return { ok: false, status: 400, error: `Неизвестный пресет «${rawName}». Доступны: ${Object.keys(PRESETS).join(', ')}` };
  }
  const preset = PRESETS[name];
  syncMappingSegments();
  const now = nowIso();
  const segments = state.manual.segments.map((segment, index) => ({
    segment: segment.segment,
    threatLevel: preset.levels[index % preset.levels.length],
    threats: [...preset.threats[index % preset.threats.length]],
  }));
  const tolls = Object.fromEntries(GATES.map((gate) => [
    gate.code,
    Object.prototype.hasOwnProperty.call(preset.tolls, gate.code) ? preset.tolls[gate.code] : gate.defaultAmount,
  ]));
  state.manual = { asOf: now, segments, tolls };
  state.mode = 'manual';
  state.current = { ...cloneValues(state.manual), updatedAt: now, source: 'preset' };
  clearTickTimer();
  persistState();
  return { ok: true, snapshot: buildSnapshot(), preset: name };
}

/** POST /__mock/random/tick: сгенерировать случайные значения сейчас (режим random). */
function generateNow() {
  syncMappingSegments();
  state.mode = 'random';
  generateRandomNow();
  if (state.random.enabled) scheduleTick();
  else clearTickTimer();
  persistState();
  return buildSnapshot();
}

/** POST /__mock/reset: фабричные дефолты (из mappings + тарифы 80/120/240). */
function resetState() {
  clearTickTimer();
  state = buildDefaultState(readThreatMapping());
  persistState();
  return buildSnapshot();
}

// ---------------------------------------------------------------------------
// Снимок для UI / API состояния
// ---------------------------------------------------------------------------

function buildSnapshot() {
  const mapping = readThreatMapping();
  const changed = syncMappingSegments(mapping);
  if (changed) persistState();

  const autoActive = state.mode === 'random' && state.random.enabled;
  return {
    service: 'mock-intel',
    version: VERSION,
    serverTime: nowIso(),
    mode: state.mode,
    autoActive,
    lastUpdatedAt: state.current.updatedAt,
    nextTickAt: autoActive && nextTickAt !== null ? new Date(nextTickAt).toISOString() : null,
    current: {
      ...cloneValues(state.current),
      updatedAt: state.current.updatedAt,
      source: state.current.source,
    },
    manual: cloneValues(state.manual),
    random: { ...state.random },
    faults: { ...state.faults },
    gates: GATES.map((gate) => ({ code: gate.code, name: gate.name })),
    limits: {
      intervalSec: [1, MAX_INTERVAL_SEC],
      level: [0, 5],
      amount: [0, MAX_AMOUNT],
      delayMs: [0, MAX_DELAY_MS],
    },
    presets: Object.entries(PRESETS).map(([id, preset]) => ({ id, label: preset.label, hint: preset.hint })),
  };
}

// ---------------------------------------------------------------------------
// Публичный контракт
// ---------------------------------------------------------------------------

/**
 * GET /threats?segments=A,B,C
 * Возвращает только запрошенные сегменты (каждый ровно один раз, в порядке запроса).
 * Без segments — все известные сегменты из state. Неизвестный сегмент -> {2, ["RAIDERS"]}.
 */
function threatsResponse(searchParams) {
  const mapping = readThreatMapping();
  const changed = syncMappingSegments(mapping);
  if (changed) persistState();

  const requested = [];
  const seen = new Set();
  for (const raw of searchParams.getAll('segments')) {
    for (const part of String(raw).split(',')) {
      const key = part.trim();
      if (!key || seen.has(key)) continue;
      seen.add(key);
      requested.push(key);
    }
  }
  if (requested.length > MAX_SEGMENTS_PER_REQUEST) {
    return {
      status: 400,
      body: { error: `Слишком много сегментов за один запрос (максимум ${MAX_SEGMENTS_PER_REQUEST})` },
    };
  }

  const byName = new Map(state.current.segments.map((segment) => [segment.segment, segment]));
  const keys = requested.length === 0 ? state.current.segments.map((segment) => segment.segment) : requested;
  const segments = keys.map((key) => {
    const known = byName.get(key);
    if (known) return cloneSegment(known);
    return { segment: key, threatLevel: FALLBACK_SEGMENT.threatLevel, threats: [...FALLBACK_SEGMENT.threats] };
  });

  return { status: 200, body: { asOf: state.current.asOf, segments } };
}

/** GET /ncr/tolls/{code} */
function tollResponse(rawCode) {
  let code = '';
  try {
    code = decodeURIComponent(rawCode).trim();
  } catch {
    code = rawCode.trim();
  }
  const gate = GATES.find((item) => item.code === code);
  if (!gate) {
    return {
      status: 404,
      body: {
        error: 'Неизвестный код КПП NCR',
        code: code || null,
        knownCodes: GATES.map((item) => item.code),
      },
    };
  }
  const amount = state.current.tolls[gate.code];
  return {
    status: 200,
    body: {
      gateCode: gate.code,
      name: gate.name,
      amount: typeof amount === 'number' ? amount : gate.defaultAmount,
      currency: 'CAPS',
      asOf: state.current.asOf,
    },
  };
}

// ---------------------------------------------------------------------------
// HTTP-слой
// ---------------------------------------------------------------------------

function baseHeaders(extra = {}) {
  return {
    'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': 'Content-Type',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'X-Content-Type-Options': 'nosniff',
    ...extra,
  };
}

function sendJson(res, status, body, extraHeaders = {}) {
  if (res.writableEnded) return;
  const payload = Buffer.from(`${JSON.stringify(body, null, 2)}\n`, 'utf8');
  res.writeHead(status, baseHeaders({
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': String(payload.length),
    ...extraHeaders,
  }));
  res.end(res.req && res.req.method === 'HEAD' ? undefined : payload);
}

const STATIC_FILES = new Map([
  ['/', { file: 'index.html', type: 'text/html; charset=utf-8' }],
  ['/index.html', { file: 'index.html', type: 'text/html; charset=utf-8' }],
  ['/style.css', { file: 'style.css', type: 'text/css; charset=utf-8' }],
  ['/app.js', { file: 'app.js', type: 'text/javascript; charset=utf-8' }],
  ['/favicon.svg', { file: 'favicon.svg', type: 'image/svg+xml' }],
]);

function sendStatic(res, entry) {
  try {
    const payload = fs.readFileSync(path.join(PUBLIC_DIR, entry.file));
    res.writeHead(200, baseHeaders({
      'Content-Type': entry.type,
      'Content-Length': String(payload.length),
    }));
    res.end(res.req && res.req.method === 'HEAD' ? undefined : payload);
  } catch (error) {
    sendJson(res, 500, { error: `Не удалось отдать ${entry.file}: ${error.message}` });
  }
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    let tooLarge = false;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > MAX_BODY_BYTES) {
        tooLarge = true;
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (tooLarge) {
        reject(Object.assign(new Error(`Тело запроса больше ${MAX_BODY_BYTES} байт`), { status: 413 }));
        return;
      }
      if (size === 0) {
        resolve(undefined);
        return;
      }
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      } catch {
        reject(Object.assign(new Error('Некорректный JSON в теле запроса'), { status: 400 }));
      }
    });
    req.on('error', (error) => reject(error));
  });
}

function methodNotAllowed(res, allowed) {
  sendJson(res, 405, { error: 'Метод не поддерживается', allowed }, { Allow: allowed.join(', ') });
}

function describeLog(method, pathname, status) {
  if (method !== 'GET' || status >= 400) {
    console.log(`[mock-intel] ${method} ${pathname} -> ${status}`);
  }
}

async function handleRequest(req, res) {
  const method = req.method || 'GET';
  let url;
  try {
    url = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`);
  } catch {
    sendJson(res, 400, { error: 'Некорректный URL' });
    return;
  }
  let pathname = url.pathname;
  if (pathname.length > 1) pathname = pathname.replace(/\/+$/, '');
  const logAndSend = (status, body, headers) => {
    describeLog(method, pathname, status);
    sendJson(res, status, body, headers);
  };

  if (method === 'OPTIONS') {
    res.writeHead(204, baseHeaders());
    res.end();
    return;
  }

  // --- служебное ---------------------------------------------------------
  if (pathname === '/health') {
    if (method !== 'GET' && method !== 'HEAD') return methodNotAllowed(res, ['GET', 'HEAD']);
    return sendJson(res, 200, {
      status: 'ok',
      service: 'mock-intel',
      version: VERSION,
      mode: state.mode,
      uptimeSec: Math.round(process.uptime()),
      now: nowIso(),
    });
  }

  if (pathname === '/favicon.ico') {
    res.writeHead(204, baseHeaders());
    res.end();
    return;
  }

  if (STATIC_FILES.has(pathname)) {
    if (method !== 'GET' && method !== 'HEAD') return methodNotAllowed(res, ['GET', 'HEAD']);
    return sendStatic(res, STATIC_FILES.get(pathname));
  }

  // --- API управления ----------------------------------------------------
  if (pathname === '/__mock/state') {
    if (method === 'GET' || method === 'HEAD') return logAndSend(200, buildSnapshot());
    if (method === 'POST') {
      let body;
      try {
        body = await readJsonBody(req);
      } catch (error) {
        return logAndSend(error.status || 400, { error: error.message });
      }
      const result = applyStatePatch(body);
      if (!result.ok) return logAndSend(result.status, { error: result.error, errors: result.errors || [result.error] });
      return logAndSend(200, result.snapshot);
    }
    return methodNotAllowed(res, ['GET', 'POST']);
  }

  if (pathname === '/__mock/manual') {
    if (method !== 'POST') return methodNotAllowed(res, ['POST']);
    let body;
    try {
      body = await readJsonBody(req);
    } catch (error) {
      return logAndSend(error.status || 400, { error: error.message });
    }
    const result = applyManual(body);
    if (!result.ok) return logAndSend(result.status, { error: result.error, errors: result.errors || [result.error] });
    return logAndSend(200, result.snapshot);
  }

  if (pathname === '/__mock/random/tick' || pathname === '/__mock/regenerate' || pathname === '/__mock/tick') {
    if (method !== 'POST') return methodNotAllowed(res, ['POST']);
    try {
      // Тело для tick не обязательно; пустое — норма, битый JSON — ошибка.
      await readJsonBody(req);
    } catch (error) {
      return logAndSend(error.status || 400, { error: error.message });
    }
    const snapshot = generateNow();
    return logAndSend(200, snapshot);
  }

  if (pathname === '/__mock/preset') {
    if (method !== 'POST') return methodNotAllowed(res, ['POST']);
    let body;
    try {
      body = await readJsonBody(req);
    } catch (error) {
      return logAndSend(error.status || 400, { error: error.message });
    }
    const result = applyPreset(body);
    if (!result.ok) return logAndSend(result.status, { error: result.error });
    return logAndSend(200, { ...result.snapshot, appliedPreset: result.preset });
  }

  if (pathname === '/__mock/reset') {
    if (method !== 'POST') return methodNotAllowed(res, ['POST']);
    try {
      await readJsonBody(req);
    } catch (error) {
      return logAndSend(error.status || 400, { error: error.message });
    }
    const snapshot = resetState();
    return logAndSend(200, snapshot);
  }

  // --- публичный контракт backend ----------------------------------------
  const isExternal = pathname === '/threats' || pathname.startsWith('/ncr/tolls/');
  if (isExternal) {
    // Инъекция сбоев: только для внешних API, не для UI и /__mock/*.
    if (state.faults.error503) {
      if (state.faults.delayMs > 0) await sleep(state.faults.delayMs);
      return logAndSend(503, {
        error: 'Service Unavailable (инъекция сбоя mock-intel)',
        injected: true,
      }, { 'Retry-After': '1' });
    }
    if (state.faults.delayMs > 0) await sleep(state.faults.delayMs);
  }

  if (pathname === '/threats') {
    if (method !== 'GET' && method !== 'HEAD') return methodNotAllowed(res, ['GET', 'HEAD']);
    const result = threatsResponse(url.searchParams);
    if (result.status !== 200) return logAndSend(result.status, result.body);
    return logAndSend(result.status, result.body, {
      'X-Mock-Mode': state.mode,
      'X-Mock-Source': state.current.source,
    });
  }

  if (pathname.startsWith('/ncr/tolls/')) {
    if (method !== 'GET' && method !== 'HEAD') return methodNotAllowed(res, ['GET', 'HEAD']);
    const code = pathname.slice('/ncr/tolls/'.length);
    const result = tollResponse(code);
    if (result.status !== 200) return logAndSend(result.status, result.body);
    return logAndSend(result.status, result.body, {
      'X-Mock-Mode': state.mode,
      'X-Mock-Source': state.current.source,
    });
  }

  if (pathname === '/ncr/tolls') {
    return logAndSend(404, { error: 'Укажите код КПП: /ncr/tolls/{code}', knownCodes: GATES.map((gate) => gate.code) });
  }

  return logAndSend(404, { error: 'Не найдено', method, path: pathname });
}

const server = http.createServer((req, res) => {
  handleRequest(req, res).catch((error) => {
    console.error('[mock-intel] внутренняя ошибка:', error);
    if (!res.headersSent) sendJson(res, 500, { error: 'Внутренняя ошибка мок-сервиса' });
    else res.end();
  });
});

// ---------------------------------------------------------------------------
// Запуск / остановка
// ---------------------------------------------------------------------------

function shutdown(signal) {
  console.log(`[mock-intel] получен ${signal}, останавливаюсь…`);
  clearTickTimer();
  server.close(() => process.exit(0));
  if (typeof server.closeIdleConnections === 'function') server.closeIdleConnections();
  // Keep-alive соединения не должны задерживать остановку контейнера/процесса.
  setTimeout(() => {
    if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
    process.exit(0);
  }, 400).unref();
}

function start() {
  loadOrInitState();
  scheduleTick();
  server.on('error', (error) => {
    console.error(`[mock-intel] ошибка сервера: ${error.message}`);
    process.exit(1);
  });
  server.listen(PORT, HOST, () => {
    const address = server.address();
    const port = address && typeof address === 'object' ? address.port : PORT;
    console.log(`[mock-intel] Wasteland Intel + NCR mock v${VERSION} слушает http://${HOST}:${port}`);
    console.log(`[mock-intel] UI: http://localhost:${port}/  ·  API: /threats, /ncr/tolls/{code}, /__mock/state`);
    console.log(`[mock-intel] mappings: ${MAPPINGS_DIR}`);
    console.log(`[mock-intel] состояние: ${STATE_FILE || 'только в памяти (MOCK_PERSIST=0)'}`);
    console.log(`[mock-intel] режим=${state.mode}, сегментов=${state.current.segments.length}, asOf=${state.current.asOf}`);
  });
}

process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));

if (require.main === module) {
  start();
}

module.exports = {
  // Экспорт для автотестов (node:test).
  start,
  server,
  PRESETS,
  GATES,
  THREAT_POOLS,
  readThreatMapping,
  buildDefaultState,
  coerceState,
  applyStatePatch,
  applyManual,
  applyPreset,
  generateNow,
  resetState,
  buildSnapshot,
  threatsResponse,
  tollResponse,
  getState: () => state,
  setStateForTests: (next) => {
    state = next;
  },
};
