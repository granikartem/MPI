import { useCallback, useEffect, useRef, useState } from 'react'
import { getRegistry, RegistryQuery, TripRegistry } from '../api'
import RegistryFilters from './RegistryFilters'
import RegistrySummary, { STATUS_ORDER } from './RegistrySummary'
import RequestList from './RequestList'

interface Props {
  organizationId: string
  role: string
  reloadToken?: number
  onOpenTrip: (id: string) => void
}

const DEFAULT_QUERY: RegistryQuery = {
  scope: 'ACTIVE',
  status: [],
  riskLevel: [],
  attentionOnly: false,
  sort: 'CREATED_DESC',
  limit: 200,
}

function errorText(e: unknown): string {
  const message = (e as { response?: { data?: { message?: string } } })?.response?.data?.message
  return message ?? 'Не удалось загрузить реестр рейсов — сервер недоступен'
}

function formatMoment(value: string): string {
  const d = new Date(value)
  return Number.isNaN(d.getTime()) ? value : d.toLocaleString('ru-RU')
}

function isFiltered(query: RegistryQuery): boolean {
  return (query.status ?? []).length > 0
    || (query.riskLevel ?? []).length > 0
    || query.attentionOnly === true
    || Boolean(query.query?.trim())
}

export default function RequestRegistry({ organizationId, role, reloadToken, onOpenTrip }: Props) {
  const [query, setQuery] = useState<RegistryQuery>(DEFAULT_QUERY)
  const [search, setSearch] = useState('')
  const [registry, setRegistry] = useState<TripRegistry | null>(null)
  const [appliedFiltered, setAppliedFiltered] = useState(false)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const issued = useRef(0)

  const load = useCallback(() => {
    const ticket = ++issued.current
    setLoading(true)
    setError(null)
    return getRegistry(organizationId, query)
      .then((data) => {
        if (ticket !== issued.current) return
        setRegistry(data)
        setAppliedFiltered(isFiltered(query))
        setError(null)
      })
      .catch((e) => {
        if (ticket !== issued.current) return
        setRegistry(null)
        setError(errorText(e))
      })
      .finally(() => {
        if (ticket === issued.current) setLoading(false)
      })
  }, [organizationId, query])

  useEffect(() => {
    load()
  }, [load, reloadToken])

  function changeScope(scope: string) {
    if (scope === query.scope) return
    setRegistry(null)
    setSearch('')
    setQuery((prev) => ({ ...prev, scope, status: [], query: undefined }))
  }

  function changeQuery(patch: RegistryQuery) {
    setQuery((prev) => ({ ...prev, ...patch }))
  }

  function resetFilters() {
    setSearch('')
    setQuery((prev) => ({ ...prev, status: [], riskLevel: [], attentionOnly: false, query: undefined }))
  }

  function resetAll() {
    setRegistry(null)
    setSearch('')
    setQuery({ ...DEFAULT_QUERY, status: [], riskLevel: [] })
  }

  const summary = registry?.summary ?? null
  const organizationEmpty = summary !== null && summary.active === 0 && summary.completed === 0

  return (
    <>
      <div className="card" data-testid="registry">
        <div className="registry-head">
          <h2>Реестр рейсов</h2>
          <div className="registry-meta">
            {registry && (
              <span className="muted small" data-testid="registry-meta">
                данные на {formatMoment(registry.generatedAt)} · показано {registry.shown} ·
                {' '}в срезе {registry.summary.scopeTotal}
                {registry.truncated && ` · выборка усечена до ${registry.limit}`}
              </span>
            )}
            {loading && <span className="muted small" data-testid="registry-loading-indicator">обновление...</span>}
            <button className="link" data-testid="registry-reload" disabled={loading} onClick={load}>
              Обновить
            </button>
          </div>
        </div>

        {error !== null ? (
          <div className="registry-state" data-testid="registry-error-state">
            <div className="error" role="alert" data-testid="registry-error">{error}</div>
            <div className="muted small">
              Частичные данные не показываются — повторите загрузку реестра.
            </div>
            <div className="registry-state-actions">
              <button data-testid="registry-retry" disabled={loading} onClick={load}>Повторить</button>
              <button data-testid="registry-reset-all" disabled={loading} onClick={resetAll}>Сбросить отбор и срез</button>
            </div>
          </div>
        ) : registry === null || summary === null ? (
          <div className="muted" data-testid="registry-loading">Загрузка реестра рейсов...</div>
        ) : organizationEmpty ? (
          <div className="registry-state" data-testid="registry-empty-organization">
            <div className="muted">В организации ещё нет заявок на перевозку.</div>
            <div className="muted small">
              Создайте первый рейс формой «Новая заявка на перевозку» выше — это прецедент UC-1.
            </div>
          </div>
        ) : (
          <>
            <RegistrySummary
              summary={summary}
              scope={registry.scope}
              scopeLabel={registry.scopeLabel}
              disabled={loading}
              showArchive={role === 'DISPATCHER' || role === 'SUPERUSER'}
              onScope={changeScope}
            />
            {registry.scope === 'COMPLETED' && (
              <form className="trip-actions" data-testid="registry-archive-search" onSubmit={(e) => {
                e.preventDefault()
                changeQuery({ query: search.trim() || undefined })
              }}>
                <label>Поиск по архиву <input type="search" data-testid="registry-archive-query" maxLength={200} value={search}
                  placeholder="Маршрут, пункт, груз или идентификатор"
                  onChange={(e) => setSearch(e.target.value)} /></label>
                <button type="submit" data-testid="registry-archive-submit" disabled={loading}>Найти</button>
              </form>
            )}
            <RegistryFilters
              scopeStatuses={STATUS_ORDER.filter((s) => s in summary.byStatus)}
              query={query}
              disabled={loading}
              onChange={changeQuery}
              onReset={resetFilters}
            />
            {registry.rows.length === 0 && (
              appliedFiltered ? (
                <div className="registry-state" data-testid="registry-empty-filtered">
                  <div className="muted">
                    Под выбранные фильтры не подошёл ни один рейс среза «{registry.scopeLabel}».
                  </div>
                  <div className="muted small">Сводка по срезу выше сохраняется без изменений.</div>
                  <button data-testid="registry-empty-reset-filters" onClick={resetFilters}>Сбросить фильтры</button>
                </div>
              ) : (
                <div className="registry-state" data-testid="registry-empty-scope">
                  <div className="muted">В срезе «{registry.scopeLabel}» пока нет рейсов.</div>
                  <div className="muted small">
                    Рейсы попадают сюда по мере изменения статуса — это прецедент UC-2.
                  </div>
                </div>
              )
            )}
          </>
        )}
      </div>

      {error === null && registry !== null && (
        <RequestList organizationId={organizationId} role={role} rows={registry.rows} onChanged={load} onOpenTrip={onOpenTrip} />
      )}
    </>
  )
}
