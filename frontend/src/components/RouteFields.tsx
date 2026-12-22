import { Fragment } from 'react'
import { Checkpoint, RequestDetail, RouteOption, RouteSelection } from '../api'
import { buildRouteGraph, findDirectEdge, findNetworkPath, NetworkPath } from '../routeGraph'

/** Черновик участка: расстояние хранится текстом, чтобы не терять «0» и «0.5» при вводе. */
export interface SegmentDraft {
  fromCode: string
  toCode: string
  distanceKm: string
}

export interface RouteDraft {
  mode: 'template' | 'manual'
  routeId: string
  routeName: string
  segments: SegmentDraft[]
  departureTime: string
}

export function routeDraft(routes: RouteOption[], points: Checkpoint[], detail?: RequestDetail): RouteDraft {
  return {
    mode: detail ? (detail.template ? 'template' : 'manual') : routes.length ? 'template' : 'manual',
    routeId: detail?.template ? detail.routeId ?? '' : routes[0]?.id ?? '',
    routeName: detail?.template ? '' : detail?.request.routeName ?? '',
    departureTime: detail ? detail.request.departureTime?.slice(0, 5) ?? '' : '06:00',
    segments: detail?.segments.length ? detail.segments.map(({ fromCode, toCode, distanceKm }) => ({
      fromCode, toCode, distanceKm: String(distanceKm),
    })) : [{ fromCode: points[0]?.code ?? '', toCode: points[1]?.code ?? '', distanceKm: '40' }],
  }
}

export function selectedSegments(draft: RouteDraft, routes: RouteOption[]): { fromCode: string; toCode: string }[] {
  return draft.mode === 'template' ? routes.find((r) => r.id === draft.routeId)?.segments ?? [] : draft.segments
}

export function selectedRoute(draft: RouteDraft): RouteSelection {
  const departureTime = draft.departureTime || undefined
  return draft.mode === 'template'
    ? { routeId: draft.routeId, departureTime }
    : {
        routeName: draft.routeName,
        segments: draft.segments.map(({ fromCode, toCode, distanceKm }) => ({
          fromCode, toCode, distanceKm: Number(distanceKm),
        })),
        departureTime,
      }
}

interface Props {
  value: RouteDraft
  onChange: (draft: RouteDraft) => void
  routes: RouteOption[]
  points: Checkpoint[]
  /** Префикс data-testid полей: экран, на котором стоит редактор маршрута. */
  testIdPrefix?: string
}

export default function RouteFields({ value, onChange, routes, points, testIdPrefix = 'route' }: Props) {
  const tid = (name: string) => `${testIdPrefix}-${name}`
  const patch = (change: Partial<RouteDraft>) => onChange({ ...value, ...change })
  const updateSegment = (index: number, change: Partial<SegmentDraft>) => {
    patch({ segments: value.segments.map((segment, i) => i === index ? { ...segment, ...change } : segment) })
  }
  const template = routes.find((route) => route.id === value.routeId)
  const options = points.map((point) => <option key={point.code} value={point.code}>{point.name}</option>)
  const graph = buildRouteGraph(routes)
  const nameOf = (code: string) => points.find((point) => point.code === code)?.name ?? code
  const applyNetworkPath = (index: number, path: NetworkPath) => {
    const replacement = path.edges.map((edge) => ({
      fromCode: edge.fromCode, toCode: edge.toCode, distanceKm: String(edge.distanceKm),
    }))
    patch({ segments: value.segments.flatMap((segment, n) => (n === index ? replacement : [segment])) })
  }

  return (
    <>
      <label>
        Время отправки
        <input type="time" data-testid={tid('departure-time')} value={value.departureTime} onChange={(e) => patch({ departureTime: e.target.value })} />
      </label>
      <div className="mode-toggle" data-testid={tid('mode')}>
        <button type="button" data-testid={tid('mode-template')} className={value.mode === 'template' ? 'active' : ''} disabled={!routes.length}
          onClick={() => patch({ mode: 'template' })}>Шаблон маршрута</button>
        <button type="button" data-testid={tid('mode-manual')} className={value.mode === 'manual' ? 'active' : ''}
          onClick={() => patch({ mode: 'manual' })}>Ручной маршрут</button>
      </div>
      {value.mode === 'template' ? (
        <>
          <label>
            Маршрут
            <select required data-testid={tid('template')} value={value.routeId} onChange={(e) => patch({ routeId: e.target.value })}>
              {routes.map((r) => <option key={r.id} value={r.id}>{r.code} · {r.name}</option>)}
            </select>
          </label>
          <ol className="route-preview" data-testid={tid('preview')}>
            {template?.segments.map((s, i) => <li key={i} data-testid={tid(`preview-segment-${i}`)}>{s.fromName} → {s.toName} · {s.distanceKm} км</li>)}
          </ol>
        </>
      ) : (
        <div className="segments" data-testid={tid('segments')}>
          <label>
            Название маршрута
            <input maxLength={255} data-testid={tid('name-input')} value={value.routeName} onChange={(e) => patch({ routeName: e.target.value })} />
          </label>
          {value.segments.map((s, i) => {
            const direct = findDirectEdge(graph, s.fromCode, s.toCode)
            const path = !direct && s.fromCode !== s.toCode ? findNetworkPath(routes, s.fromCode, s.toCode) : null
            return (
              <Fragment key={i}>
                <div className="segment-row" data-testid={tid(`segment-${i}`)}>
                  <select aria-label={`Участок ${i + 1}, откуда`} data-testid={tid(`segment-${i}-from`)} required value={s.fromCode}
                    onChange={(e) => updateSegment(i, { fromCode: e.target.value })}>{options}</select>
                  <span>→</span>
                  <select aria-label={`Участок ${i + 1}, куда`} data-testid={tid(`segment-${i}-to`)} required value={s.toCode}
                    onChange={(e) => updateSegment(i, { toCode: e.target.value })}>{options}</select>
                  <input aria-label={`Участок ${i + 1}, расстояние в км`} data-testid={tid(`segment-${i}-distance`)} type="number" step="any" min={0.01} required
                    placeholder="Например, 40" value={s.distanceKm}
                    onFocus={(e) => e.currentTarget.select()}
                    onChange={(e) => updateSegment(i, { distanceKm: e.target.value })} />
                  <button type="button" className="link" aria-label="Удалить участок" data-testid={tid(`segment-${i}-remove`)} disabled={value.segments.length === 1}
                    onClick={() => patch({ segments: value.segments.filter((_, n) => n !== i) })}>×</button>
                </div>
                {!direct && s.fromCode !== s.toCode && (
                  path ? (
                    <div className="route-network-hint" data-testid={tid(`segment-${i}-network-hint`)}>
                      <span>Прямого участка нет — по сети: {path.codes.map(nameOf).join(' → ')} · {path.distanceKm} км</span>{' '}
                      <button type="button" className="link" data-testid={tid(`segment-${i}-network-apply`)}
                        onClick={() => applyNetworkPath(i, path)}>Разбить по сети</button>
                    </div>
                  ) : (
                    <div className="route-network-hint route-network-hint--offline" data-testid={tid(`segment-${i}-network-hint`)}>
                      Прямого участка и пути по сети нет — участок останется прямым (вне сети)
                    </div>
                  )
                )}
              </Fragment>
            )
          })}
          <button type="button" className="link" data-testid={tid('segment-add')} onClick={() => {
            const fromCode = value.segments[value.segments.length - 1]?.toCode ?? ''
            const index = points.findIndex((point) => point.code === fromCode)
            const toCode = points[(index + 1) % points.length]?.code ?? ''
            patch({ segments: [...value.segments, { fromCode, toCode, distanceKm: '40' }] })
          }}>+ участок</button>
        </div>
      )}
    </>
  )
}
