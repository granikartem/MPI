import { Checkpoint, RouteOption } from '../api'
import './RouteMap.css'

export interface RouteMapSegment {
  fromCode: string
  toCode: string
  distanceKm?: number
}

interface Props {
  points: Checkpoint[]
  /** Шаблоны маршрутов: рисуются фоном, чтобы карта показывала всю сеть. */
  routes?: RouteOption[]
  /** Участки выбранного/редактируемого маршрута — подсвечиваются. */
  segments?: RouteMapSegment[]
  testIdPrefix?: string
  /** Компактный режим для карточки рейса. */
  compact?: boolean
}

const VIEW_W = 660
const VIEW_H = 400
const X0 = 34
const X1 = 630
const Y0 = 26
const Y1 = 376

/** Короткие подписи для плотной карты; полное имя остаётся в title/aria-label. */
const SHORT_NAMES: Record<string, string> = {
  GOODSPRINGS: 'Goodsprings',
  PRIMM: 'Primm',
  NIPTON: 'Nipton',
  NOVAC: 'Novac',
  NEW_VEGAS: 'New Vegas',
  MOJAVE_OUTPOST: 'Mojave Outpost',
  REPCONN: 'Repconn',
  JACOBSTOWN: 'Jacobstown',
  HIDDEN_VALLEY: 'Hidden Valley',
  RED_ROCK: 'Red Rock',
  QUARRY_JUNCTION: 'Quarry Jct',
  SLOAN: 'Sloan',
  BLACK_MOUNTAIN: 'Black Mtn',
  BOULDER_CITY: 'Boulder City',
  FREESIDE: 'Freeside',
  CAMP_MCCARRAN: 'McCarran',
  CAMP_FORLORN_HOPE: 'Forlorn Hope',
  NELSON: 'Nelson',
  COTTONWOOD_COVE: 'Cottonwood',
  SEARCHLIGHT: 'Searchlight',
  THE_FORT: 'The Fort',
}

function percentX(p: Checkpoint): number {
  return p.mapX == null ? 50 : Math.max(0, Math.min(100, p.mapX))
}

function percentY(p: Checkpoint): number {
  return p.mapY == null ? 50 : Math.max(0, Math.min(100, p.mapY))
}

/**
 * Схема маршрутов Мохава (UC-5, UC-6): все контрольные точки и сеть шаблонных маршрутов,
 * выбранный или редактируемый маршрут подсвечивается. Координаты приходят из /api/checkpoints.
 */
export default function RouteMap({ points, routes = [], segments = [], testIdPrefix = 'route', compact = false }: Props) {
  const tid = (name: string) => (name ? `${testIdPrefix}-map-${name}` : `${testIdPrefix}-map`)
  const placed = points
    .filter((p) => p.mapX != null && p.mapY != null)
    .map((p) => ({
      point: p,
      x: X0 + (percentX(p) / 100) * (X1 - X0),
      y: Y0 + (percentY(p) / 100) * (Y1 - Y0),
    }))
  const byCode = new Map(placed.map((n) => [n.point.code, n]))

  type Edge = { key: string; from: string; to: string }
  const allEdges = new Map<string, Edge>()
  for (const route of routes) {
    for (const s of route.segments) {
      const key = `${s.fromCode}>${s.toCode}`
      if (!allEdges.has(key)) allEdges.set(key, { key, from: s.fromCode, to: s.toCode })
    }
  }
  const activeEdges: Edge[] = []
  const activeCodes = new Set<string>()
  for (const s of segments) {
    const key = `${s.fromCode}>${s.toCode}`
    activeEdges.push({ key, from: s.fromCode, to: s.toCode })
    activeCodes.add(s.fromCode)
    activeCodes.add(s.toCode)
  }

  const distance = segments.reduce((sum, s) => sum + (s.distanceKm ?? 0), 0)
  const stops = new Set<string>()
  for (const s of segments) {
    stops.add(s.fromCode)
    stops.add(s.toCode)
  }
  const hasActive = segments.length > 0

  // Рёбра сети: фоном все уникальные связи, поверх — выбранные участки.
  const backgroundEdges = [...allEdges.values()].filter((e) => byCode.has(e.from) && byCode.has(e.to))

  if (placed.length === 0) {
    return (
      <div className={`route-map ${compact ? 'route-map--compact' : ''}`} data-testid={tid('')}>
        <div className="route-map-empty" data-testid={tid('empty')}>Карта маршрутов загружается…</div>
      </div>
    )
  }

  return (
    <section className={`route-map ${compact ? 'route-map--compact' : ''}`} data-testid={tid('')} aria-label="Карта маршрутов Мохава">
      <div className="route-map-head">
        <div className="route-map-title">
          <span className="route-map-compass" aria-hidden="true">✦</span> Карта маршрутов Мохава
        </div>
        <div className="route-map-meta" data-testid={tid('summary')}>
          {hasActive
            ? <>Маршрут: {[...stops].length} точек · {Math.round(distance)} км</>
            : <>{placed.length} локаций · {routes.length} шаблонов</>}
        </div>
      </div>
      <div className="route-map-canvas">
        <svg viewBox={`0 0 ${VIEW_W} ${VIEW_H}`} role="img" aria-label="Схема маршрутов Мохава" data-testid={tid('svg')}>
          <defs>
            <linearGradient id="route-map-sand" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0%" stopColor="#16200f" />
              <stop offset="55%" stopColor="#1c2714" />
              <stop offset="100%" stopColor="#241d10" />
            </linearGradient>
            <pattern id="route-map-grid" width="44" height="44" patternUnits="userSpaceOnUse">
              <path d="M 44 0 L 0 0 0 44" fill="none" stroke="#2e3c24" strokeWidth="0.6" />
            </pattern>
          </defs>
          <rect x="0" y="0" width={VIEW_W} height={VIEW_H} fill="url(#route-map-sand)" />
          <rect x="0" y="0" width={VIEW_W} height={VIEW_H} fill="url(#route-map-grid)" />
          <text x="14" y="20" className="route-map-watermark" aria-hidden="true">MOJAVE WASTELAND · ROUTE NETWORK</text>
          <text x={VIEW_W - 14} y="20" textAnchor="end" className="route-map-watermark" aria-hidden="true">N ↑</text>

          {backgroundEdges.map((e) => {
            const a = byCode.get(e.from)!
            const b = byCode.get(e.to)!
            const active = activeEdges.some((s) => s.from === e.from && s.to === e.to)
            return (
              <line
                key={e.key}
                data-testid={active ? tid(`edge-${e.from}-${e.to}`) : undefined}
                className={`route-map-edge ${active ? 'route-map-edge--active' : ''}`}
                x1={a.x} y1={a.y} x2={b.x} y2={b.y}
              />
            )
          })}
          {/* Ручные участки, которых нет среди шаблонов. */}
          {activeEdges
            .filter((e) => !allEdges.has(e.key) && byCode.has(e.from) && byCode.has(e.to))
            .map((e) => {
              const a = byCode.get(e.from)!
              const b = byCode.get(e.to)!
              return (
                <line
                  key={`manual-${e.key}`}
                  data-testid={tid(`edge-${e.from}-${e.to}`)}
                  className="route-map-edge route-map-edge--active"
                  x1={a.x} y1={a.y} x2={b.x} y2={b.y}
                />
              )
            })}

          {placed.map(({ point, x, y }) => {
            const active = activeCodes.has(point.code)
            const pctX = percentX(point)
            const pctY = percentY(point)
            const anchor = pctX > 80 ? 'end' : pctX < 20 ? 'start' : 'middle'
            const dx = anchor === 'end' ? -9 : anchor === 'start' ? 9 : 0
            const dy = pctY > 84 ? -10 : 15
            return (
              <g
                key={point.code}
                data-testid={tid(`node-${point.code}`)}
                data-code={point.code}
                className={`route-map-node ${active ? 'route-map-node--active' : ''}`}
              >
                <title>{point.name}</title>
                <circle cx={x} cy={y} r={active ? 6.5 : 4} />
                <text x={x + dx} y={y + dy} textAnchor={anchor}>{SHORT_NAMES[point.code] ?? point.name}</text>
              </g>
            )
          })}
        </svg>
      </div>
      <div className="route-map-legend">
        <span><i className="route-map-legend-line" /> выбранный маршрут</span>
        <span><i className="route-map-legend-dot" /> контрольная точка</span>
        <span className="route-map-hint">Нажмите на шаблон в списке — маршрут подсветится на карте</span>
      </div>
    </section>
  )
}
