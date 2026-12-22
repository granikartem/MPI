import { RouteOption } from './api'

/**
 * Граф шаблонных маршрутов (UC-5): узлы — контрольные точки, рёбра — участки шаблонов.
 *
 * Используется картой и редактором ручного маршрута: если введённый вручную участок
 * «откуда → куда» не совпадает ни с одним ребром сети, маршрут прокладывается по сети
 * через промежуточные города (кратчайший путь по расстоянию). Если пути по сети нет,
 * участок остаётся прямым и помечается как «вне сети».
 */

export interface GraphEdge {
  /** Канонический ключ неориентированной пары: коды в алфавитном порядке. */
  key: string
  a: string
  b: string
  distanceKm: number
  routeId: string
  routeName: string
}

export interface NetworkPathEdge {
  fromCode: string
  toCode: string
  distanceKm: number
}

export interface NetworkPath {
  codes: string[]
  edges: NetworkPathEdge[]
  distanceKm: number
}

export interface RoutedSegment {
  fromCode: string
  toCode: string
  distanceKm: number
  /** true — ребро есть в графе шаблонных маршрутов. */
  onNetwork: boolean
  /** true — сегмент получен разбиением ручного участка по сети. */
  expanded: boolean
}

export interface ViaRoute {
  fromCode: string
  toCode: string
  codes: string[]
  distanceKm: number
}

export interface RoutingResult {
  segments: RoutedSegment[]
  /** Сумма расстояний, введённых пользователем (для шаблона — сумма участков шаблона). */
  enteredDistanceKm: number
  /** Сумма расстояний по сети шаблонов. */
  networkDistanceKm: number
  /** Хотя бы один ручной участок разложен по сети через промежуточные города. */
  expanded: boolean
  via: ViaRoute[]
  offNetwork: Array<{ fromCode: string; toCode: string }>
}

export function pairKey(a: string, b: string): string {
  return a < b ? `${a}|${b}` : `${b}|${a}`
}

/** Неориентированные рёбра сети шаблонов (дорога соединяет точки в обе стороны). */
export function buildRouteGraph(routes: RouteOption[]): Map<string, GraphEdge> {
  const edges = new Map<string, GraphEdge>()
  for (const route of routes) {
    for (const s of route.segments) {
      const key = pairKey(s.fromCode, s.toCode)
      if (!edges.has(key)) {
        edges.set(key, {
          key, a: s.fromCode, b: s.toCode, distanceKm: s.distanceKm, routeId: route.id, routeName: route.name,
        })
      }
    }
  }
  return edges
}

export function findDirectEdge(edges: Map<string, GraphEdge>, fromCode: string, toCode: string): GraphEdge | undefined {
  if (!fromCode || !toCode || fromCode === toCode) return undefined
  return edges.get(pairKey(fromCode, toCode))
}

/** Кратчайший путь по сети шаблонов (алгоритм Дейкстры, рёбра неориентированные). */
export function findNetworkPath(routes: RouteOption[], fromCode: string, toCode: string): NetworkPath | null {
  if (!fromCode || !toCode || fromCode === toCode) return null
  const graph = buildRouteGraph(routes)
  const adj = new Map<string, Array<{ to: string; edge: GraphEdge }>>()
  for (const edge of graph.values()) {
    if (!adj.has(edge.a)) adj.set(edge.a, [])
    if (!adj.has(edge.b)) adj.set(edge.b, [])
    adj.get(edge.a)!.push({ to: edge.b, edge })
    adj.get(edge.b)!.push({ to: edge.a, edge })
  }
  if (!adj.has(fromCode) || !adj.has(toCode)) return null

  const dist = new Map<string, number>([[fromCode, 0]])
  const prev = new Map<string, { node: string; edge: GraphEdge }>()
  const visited = new Set<string>()
  for (;;) {
    let current: string | null = null
    let best = Infinity
    for (const [node, d] of dist) {
      if (!visited.has(node) && d < best) { best = d; current = node }
    }
    if (current === null) break
    if (current === toCode) break
    visited.add(current)
    for (const { to, edge } of adj.get(current) ?? []) {
      if (visited.has(to)) continue
      const next = best + edge.distanceKm
      if (next < (dist.get(to) ?? Infinity)) {
        dist.set(to, next)
        prev.set(to, { node: current, edge })
      }
    }
  }
  if (!dist.has(toCode)) return null

  const edges: NetworkPathEdge[] = []
  const codes: string[] = [toCode]
  let cursor = toCode
  while (cursor !== fromCode) {
    const step = prev.get(cursor)
    if (!step) return null
    edges.unshift({ fromCode: step.node, toCode: cursor, distanceKm: step.edge.distanceKm })
    codes.unshift(step.node)
    cursor = step.node
  }
  return { codes, edges, distanceKm: dist.get(toCode)! }
}

/**
 * Раскладывает участки (шаблон или ручной ввод) по графу сети:
 *  - участок есть в сети → подсвечивается как есть;
 *  - участка нет → кратчайший путь по сети через промежуточные города;
 *  - пути по сети нет → участок остаётся прямым (off-network).
 */
export function resolveRouteSegments(
  segments: ReadonlyArray<{ fromCode: string; toCode: string; distanceKm?: number }>,
  routes: RouteOption[],
): RoutingResult {
  const graph = buildRouteGraph(routes)
  const result: RoutedSegment[] = []
  const via: ViaRoute[] = []
  const offNetwork: Array<{ fromCode: string; toCode: string }> = []
  let enteredDistanceKm = 0
  let networkDistanceKm = 0
  let expanded = false

  for (const segment of segments) {
    const entered = Number.isFinite(segment.distanceKm) ? (segment.distanceKm as number) : 0
    enteredDistanceKm += entered
    const direct = findDirectEdge(graph, segment.fromCode, segment.toCode)
    if (direct) {
      result.push({
        fromCode: segment.fromCode, toCode: segment.toCode, distanceKm: entered,
        onNetwork: true, expanded: false,
      })
      networkDistanceKm += direct.distanceKm
      continue
    }
    const path = findNetworkPath(routes, segment.fromCode, segment.toCode)
    if (path && path.edges.length > 0) {
      expanded = true
      via.push({
        fromCode: segment.fromCode, toCode: segment.toCode, codes: path.codes, distanceKm: path.distanceKm,
      })
      for (const edge of path.edges) {
        result.push({ ...edge, onNetwork: true, expanded: true })
      }
      networkDistanceKm += path.distanceKm
    } else {
      offNetwork.push({ fromCode: segment.fromCode, toCode: segment.toCode })
      result.push({
        fromCode: segment.fromCode, toCode: segment.toCode, distanceKm: entered,
        onNetwork: false, expanded: false,
      })
      networkDistanceKm += entered
    }
  }

  return { segments: result, enteredDistanceKm, networkDistanceKm, expanded, via, offNetwork }
}
