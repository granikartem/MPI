import { useEffect, useRef, useState } from 'react'
import {
  apiError, Checkpoint, CurrentUser, getPreparation, getRequestDetail, getStatusHistory, Preparation,
  RequestDetail, RouteOption, StatusHistoryEntry, updateCargoValue, updateRoute,
} from '../api'
import { DeliveryQueue } from '../deliveryQueue'
import { FieldQueue } from '../fieldQueue'
import { getOperations, Operations } from '../operationsApi'
import DeliverySection from './DeliverySection'
import FieldOperations from './FieldOperations'
import FinanceSection from './FinanceSection'
import ReceptionSection from './ReceptionSection'
import RouteFields, { RouteDraft, routeDraft, selectedRoute } from './RouteFields'
import RouteMap from './RouteMap'
import StatusBadge from './StatusBadge'
import TeamSection from './TeamSection'
import { ManifestSection, SuppliesSection } from './WarehouseSections'

interface Props {
  id: string
  organizationId: string
  user: CurrentUser
  routes: RouteOption[]
  checkpoints: Checkpoint[]
  reloadToken: number
  queue: DeliveryQueue
  fieldQueue: FieldQueue
  onClose: () => void
  onChanged: () => void
}

interface Documents {
  detail: RequestDetail
  preparation: Preparation
  history: StatusHistoryEntry[]
}

const formatNumber = new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 2 })

export default function TripDetail({
  id, organizationId, user, routes, checkpoints, reloadToken, queue, fieldQueue, onClose, onChanged,
}: Props) {
  const [documents, setDocuments] = useState<Documents | null>(null)
  const [operations, setOperations] = useState<Operations | null>(null)
  const [operationsError, setOperationsError] = useState('')
  const [route, setRoute] = useState<RouteDraft | null>(null)
  const [cargoValue, setCargoValue] = useState<string | null>(null)
  const [loadingError, setLoadingError] = useState<string | null>(null)
  const [saveError, setSaveError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const lastLoad = useRef(0)

  function load() {
    const ticket = ++lastLoad.current
    setLoadingError(null)
    getOperations(id, organizationId).then((value) => {
      if (ticket === lastLoad.current) {
        setOperations(value)
        setOperationsError('')
      }
    }).catch((e) => {
      if (ticket === lastLoad.current && navigator.onLine) {
        setOperationsError(apiError(e, 'Не удалось загрузить полевой журнал'))
      }
    })
    Promise.all([getRequestDetail(id, organizationId), getPreparation(id, organizationId), getStatusHistory(id, organizationId)])
      .then(([detail, preparation, history]) => {
        if (ticket === lastLoad.current) setDocuments({ detail, preparation, history })
      }).catch((e) => {
        if (ticket === lastLoad.current) setLoadingError(apiError(e, 'Не удалось загрузить документы рейса'))
      })
  }

  useEffect(() => {
    load()
    return () => { lastLoad.current += 1 }
  }, [id, organizationId, reloadToken])

  function save(e: React.FormEvent, patch: () => Promise<unknown>, done: () => void) {
    e.preventDefault()
    setSaveError(null)
    setBusy(true)
    patch().then(() => { done(); onChanged() })
      .catch((e) => setSaveError(apiError(e, 'Не удалось сохранить изменения')))
      .finally(() => setBusy(false))
  }

  function renderDocuments({ detail, preparation, history }: Documents) {
    const { request } = detail
    const inPreparation = ['DRAFT', 'READY'].includes(request.status)
    const dispatcher = user.role === 'DISPATCHER'
    const warehouse = user.role === 'WAREHOUSE_KEEPER'
    const mayReconcile = detail.request.legacyInProgress === true
    const arrival = request.etaArrival?.replace('T', ' ').slice(0, 16)

    return (
      <>
        <p data-testid="trip-path">{request.origin} → {request.destination} · <StatusBadge status={request.status} label={request.statusLabel} testId="trip-status" /></p>
        <section className="trip-section" data-testid="trip-route-section">
          <h3>Маршрут и ETA</h3>
          <p data-testid="trip-route-name">{request.routeCode} {request.routeName ?? 'Маршрут не выбран'}</p>
          {detail.segments.length > 0 && (
            <div className="registry-table"><table className="inner" data-testid="trip-segments">
              <thead><tr><th>Участок</th><th>Расстояние</th><th>Время</th></tr></thead>
              <tbody>{detail.segments.map((s, i) => <tr key={i} data-testid={`trip-segment-${i}`}>
                <td>{s.fromName} → {s.toName}</td>
                <td>{formatNumber.format(s.distanceKm)} км</td><td>{formatNumber.format(s.distanceKm / 4)} ч</td>
              </tr>)}</tbody>
            </table></div>
          )}
          {request.etaHours !== null && (
            <>
              <p data-testid="trip-eta">Прибытие · {arrival ?? '—'} · {formatNumber.format(request.etaHours)} ч в пути</p>
              <p className="muted small" data-testid="trip-eta-note">Расчёт при 4 км/ч. Данных о длительности задержек нет.
                {!request.departureTime && ' Для даты без времени принято отправление в 00:00.'}</p>
            </>
          )}
          <RouteMap points={checkpoints} routes={routes} compact testIdPrefix="trip-route"
            segments={detail.segments.map(({ fromCode, toCode, distanceKm }) => ({ fromCode, toCode, distanceKm }))} />
          {dispatcher && inPreparation && route === null && <button type="button" data-testid="trip-route-edit" disabled={!checkpoints.length}
            onClick={() => setRoute(routeDraft(routes, checkpoints, detail))}>Изменить маршрут</button>}
          {route && <form data-testid="trip-route-form" onSubmit={(e) => save(e, () => updateRoute(id, selectedRoute(route)), () => setRoute(null))}>
            <RouteFields value={route} onChange={setRoute} routes={routes} points={checkpoints} testIdPrefix="trip-route" />
            <div className="trip-actions">
              <button type="submit" data-testid="trip-route-save" disabled={busy}>Сохранить маршрут</button>
              <button type="button" className="link" data-testid="trip-route-cancel" disabled={busy}
                onClick={() => { setRoute(null); setSaveError(null) }}>Отмена</button>
            </div>
          </form>}
        </section>

        <section className="trip-section" data-testid="trip-cargo-section">
          <h3>Ценность груза и рекомендация</h3>
          <p data-testid="trip-cargo">{request.cargoDescription && `${request.cargoDescription} · `}{formatNumber.format(request.cargoValueCaps)} крышек</p>
          {dispatcher && inPreparation && cargoValue === null && <button type="button" data-testid="trip-cargo-edit"
            onClick={() => setCargoValue(String(request.cargoValueCaps))}>Изменить ценность</button>}
          {cargoValue !== null && <form data-testid="trip-cargo-form" onSubmit={(e) => save(e,
            () => updateCargoValue(id, Number(cargoValue)), () => setCargoValue(null))}>
            <label>Ценность груза (крышек) <input type="number" data-testid="trip-cargo-value" step={1} min={0} max={2147483647}
              required value={cargoValue} onChange={(e) => setCargoValue(e.target.value)} /></label>
            <div className="trip-actions">
              <button type="submit" data-testid="trip-cargo-save" disabled={busy}>Сохранить и пересчитать риск</button>
              <button type="button" className="link" data-testid="trip-cargo-cancel" disabled={busy}
                onClick={() => { setCargoValue(null); setSaveError(null) }}>Отмена</button>
            </div>
          </form>}
          {preparation.recommendation ? (
            <>
              <p className="rec" data-testid="trip-recommendation">{preparation.recommendation.message} · risk_score {request.riskScore}</p>
              <p className="muted small" data-testid="trip-guards">Назначено охраны · {preparation.team.crew.filter((member) => member.role === 'GUARD' && member.active).length}
                {' '}из {preparation.recommendation.minimumGuards} рекомендованных.</p>
              {preparation.riskStatus === 'STALE' && <p className="muted small" data-testid="trip-risk-stale">Данные об угрозах устарели.</p>}
            </>
          ) : <p className="muted small" data-testid="trip-recommendation-empty">Рекомендация появится после расчёта риска.</p>}
          {saveError && <p className="error" role="alert" data-testid="trip-save-error">{saveError}</p>}
        </section>

        <TeamSection id={id} team={preparation.team} onSaved={onChanged}
          mayEdit={dispatcher && (inPreparation || (mayReconcile && preparation.team.missingRoles.length > 0))} />
        <ManifestSection id={id} manifest={preparation.manifest} onSaved={onChanged}
          mayEdit={warehouse && (inPreparation || (mayReconcile && preparation.manifest === null))} />
        <SuppliesSection id={id} supplies={preparation.supplies} onSaved={onChanged} warehouse={warehouse}
          mayEdit={warehouse && inPreparation} />
        {operations && <FieldOperations id={id} status={request.status} operations={operations}
          crew={preparation.team.crew} user={user} queue={fieldQueue} onChanged={onChanged} />}
        {operationsError && <p role="status" data-testid="trip-operations-error">{operationsError}</p>}
        <DeliverySection id={id} manifest={preparation.manifest} delivery={preparation.delivery} queue={queue}
          mayConfirm={user.role === 'CARAVAN_MASTER' && request.status === 'EN_ROUTE'
            && preparation.team.crew.some((member) => member.role === 'CARAVAN_MASTER' && member.userId === user.userId)} />
        {operations && ['DELIVERED', 'CLOSED'].includes(request.status) &&
          <ReceptionSection id={id} manifest={preparation.manifest} delivery={preparation.delivery}
            reception={operations.reception} mayReceive={operations.mayReceive}
            master={user.role === 'CARAVAN_MASTER'} onChanged={onChanged} />}
        {dispatcher && ['DELIVERED', 'CLOSED'].includes(request.status) && <FinanceSection id={id} />}

        <section className="trip-section" data-testid="trip-history">
          <h3>История статусов</h3>
          {history.length > 0 ? <ul>{history.map((event) => (
            <li key={event.id} data-testid={`trip-history-row-${event.id}`}>
              {new Date(event.occurredAt).toLocaleString('ru-RU')} · {event.toLabel}
              {event.actorName && ` · ${event.actorName}`}
              {event.reason && ` · ${event.reason}`}
            </li>
          ))}</ul> : <p className="muted small" data-testid="trip-history-empty">История пуста.</p>}
        </section>
      </>
    )
  }

  return (
    <div className="modal-overlay" data-testid="trip-overlay" onClick={onClose}>
      <div className="modal trip-dialog" data-testid="trip-detail" data-request-id={id} role="dialog" aria-modal="true" aria-labelledby="trip-title"
        onClick={(e) => e.stopPropagation()}>
        <div className="modal-head">
          <h3 id="trip-title">Карточка рейса</h3>
          <button type="button" className="link" aria-label="Закрыть карточку" data-testid="trip-close" onClick={onClose}>×</button>
        </div>
        {loadingError && <div role="alert" className="error" data-testid="trip-load-error">{loadingError} <button type="button" data-testid="trip-load-retry" onClick={load}>Повторить</button></div>}
        {documents ? renderDocuments(documents) : !loadingError && <p className="muted" data-testid="trip-loading">Загрузка…</p>}
      </div>
    </div>
  )
}
