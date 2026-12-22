import { Checkpoint, RouteOption } from '../api'
import { buildRouteGraph, pairKey, resolveRouteSegments } from '../routeGraph'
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
 *
 * Карта — граф сети шаблонов. Если ручной участок «откуда → куда» не совпадает с ребром сети,
 * он раскладывается по кратчайшему пути через промежуточные города (см. routeGraph.ts);
 * если пути по сети нет — рисуется пунктиром как участок «вне сети».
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
  const nameByCode = new Map(points.map((p) => [p.code, p.name]))
  const pointName = (code: string) => nameByCode.get(code) ?? code

  // Рёбра сети шаблонов: фоном все уникальные связи.
  const graph = buildRouteGraph(routes)
  const backgroundEdges = [...graph.values()].filter((e) => byCode.has(e.a) && byCode.has(e.b))

  // Участки маршрута; ручные вне сети раскладываются по графу через промежуточные города.
  const routing = resolveRouteSegments(segments, routes)
  const activeKeys = new Set(routing.segments.map((s) => pairKey(s.fromCode, s.toCode)))
  const stops = new Set<string>()
  for (const s of routing.segments) {
    stops.add(s.fromCode)
    stops.add(s.toCode)
  }
  const hasActive = segments.length > 0
  const offNetwork = routing.offNetwork.filter((s) => s.fromCode !== s.toCode && byCode.has(s.fromCode) && byCode.has(s.toCode))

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
            ? `Маршрут: ${stops.size} точек · ${Math.round(routing.enteredDistanceKm)} км`
              + (routing.expanded ? ` · по сети ${Math.round(routing.networkDistanceKm)} км` : '')
            : `${placed.length} локаций · ${routes.length} шаблонов`}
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
            const a = byCode.get(e.a)!
            const b = byCode.get(e.b)!
            const active = activeKeys.has(e.key)
            return (
              <line
                key={e.key}
                data-testid={active ? tid(`edge-${e.a}-${e.b}`) : undefined}
                className={`route-map-edge ${active ? 'route-map-edge--active' : ''}`}
                x1={a.x} y1={a.y} x2={b.x} y2={b.y}
              />
            )
          })}
          {/* Ручные участки, для которых пути по сети не нашлось: прямой пунктир «вне сети». */}
          {offNetwork.map((e) => {
            const a = byCode.get(e.fromCode)!
            const b = byCode.get(e.toCode)!
            return (
              <line
                key={`offline-${e.fromCode}-${e.toCode}`}
                data-testid={tid(`edge-offline-${e.fromCode}-${e.toCode}`)}
                className="route-map-edge route-map-edge--offline"
                x1={a.x} y1={a.y} x2={b.x} y2={b.y}
              />
            )
          })}

          {placed.map(({ point, x, y }) => {
            const active = stops.has(point.code)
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
      {routing.via.map((v) => (
        <div className="route-map-via" key={`via-${v.fromCode}-${v.toCode}`} data-testid={tid(`via-${v.fromCode}-${v.toCode}`)}>
          <span aria-hidden="true">↪</span> Прямого участка {pointName(v.fromCode)} → {pointName(v.toCode)} в сети нет —
          маршрут проложен по сети: {v.codes.map(pointName).join(' → ')} · {Math.round(v.distanceKm)} км.
        </div>
      ))}
      {offNetwork.length > 0 && (
        <div className="route-map-via route-map-via--offline" data-testid={tid('offline-note')}>
          <span aria-hidden="true">↪</span> Участок вне сети: {offNetwork.map((s) => `${pointName(s.fromCode)} → ${pointName(s.toCode)}`).join(', ')} —
          показан прямой пунктирной линией.
        </div>
      )}
      <div className="route-map-legend">
        <span><i className="route-map-legend-line" /> выбранный маршрут</span>
        <span><i className="route-map-legend-dot" /> контрольная точка</span>
        {offNetwork.length > 0 && <span><i className="route-map-legend-line route-map-legend-line--offline" /> вне сети</span>}
        <span className="route-map-hint">Нажмите на шаблон в списке — маршрут подсветится на карте</span>
      </div>
    </section>
  )
}
