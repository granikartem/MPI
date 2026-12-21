import { useEffect, useState } from 'react'
import { apiError, CaravanRequest, Checkpoint, createRequest, RouteOption } from '../api'
import RouteFields, { routeDraft, selectedRoute, selectedSegments } from './RouteFields'
import RouteMap from './RouteMap'

interface Props {
  organizationId: string
  routes: RouteOption[]
  checkpoints: Checkpoint[]
  onCreated: (request: CaravanRequest) => void
}

const DEFAULT_DEPARTURE_DATE = '2287-10-21'
const DEFAULT_CARGO_VALUE = '5000'

export default function RequestForm({ organizationId, routes, checkpoints, onCreated }: Props) {
  const [route, setRoute] = useState(() => routeDraft(routes, checkpoints))
  const [routeTouched, setRouteTouched] = useState(false)
  const [departureDate, setDepartureDate] = useState(DEFAULT_DEPARTURE_DATE)
  const [cargoDescription, setCargoDescription] = useState('')
  const [cargoValueCaps, setCargoValueCaps] = useState(DEFAULT_CARGO_VALUE)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  // Дефект 4 аудита: routes и checkpoints приходят независимо, а routeDraft строится при монтировании.
  // Если маршруты загрузились позже контрольных точек, форма оставалась в ручном режиме без выбора шаблона.
  useEffect(() => {
    if (!routeTouched && routes.length > 0 && route.mode === 'manual' && !route.routeName) {
      setRoute(routeDraft(routes, checkpoints))
    }
  }, [routes, checkpoints, routeTouched, route.mode, route.routeName])

  const segments = selectedSegments(route, routes)
  const origin = checkpoints.find((point) => point.code === segments[0]?.fromCode)?.name ?? ''
  const destination = checkpoints.find((point) => point.code === segments[segments.length - 1]?.toCode)?.name ?? ''
  const mapSegments = route.mode === 'template'
    ? routes.find((r) => r.id === route.routeId)?.segments ?? []
    : route.segments.map((seg) => ({ fromCode: seg.fromCode, toCode: seg.toCode, distanceKm: Number(seg.distanceKm) || 0 }))

  async function submit(e: React.FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const request = await createRequest({
        ...selectedRoute(route), organizationId, origin, destination, departureDate, cargoDescription,
        cargoValueCaps: Number(cargoValueCaps),
      })
      // Успешная заявка открывается в карточке, а форма очищается — повторная отправка не создаёт дубль.
      setRoute(routeDraft(routes, checkpoints))
      setRouteTouched(false)
      setDepartureDate(DEFAULT_DEPARTURE_DATE)
      setCargoDescription('')
      setCargoValueCaps(DEFAULT_CARGO_VALUE)
      onCreated(request)
    } catch (e) {
      setError(apiError(e, 'Ошибка создания заявки'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="card" data-testid="request-form" onSubmit={submit}>
      <h2>Новая заявка на перевозку</h2>
      <label>
        Дата отправки
        <input type="date" data-testid="request-form-departure-date" value={departureDate} onChange={(e) => setDepartureDate(e.target.value)} required />
      </label>
      <RouteFields value={route} onChange={(next) => { setRouteTouched(true); setRoute(next) }} routes={routes} points={checkpoints} testIdPrefix="request-form-route" />
      <RouteMap points={checkpoints} routes={routes} segments={mapSegments} testIdPrefix="request-form-route" />
      <p className="muted small" data-testid="request-form-path">Путь заявки · {origin || '—'} → {destination || '—'}</p>
      <label>
        Описание груза
        <input maxLength={2000} data-testid="request-form-cargo-description" placeholder="Например, медикаменты, патроны..."
          value={cargoDescription} onChange={(e) => setCargoDescription(e.target.value)} />
      </label>
      <label>
        Ценность груза (крышек)
        <input type="number" data-testid="request-form-cargo-value" min={0} max={2147483647} step={1} required
          placeholder="Например, 5000" value={cargoValueCaps}
          onFocus={(e) => e.currentTarget.select()}
          onChange={(e) => setCargoValueCaps(e.target.value)} />
      </label>
      {error && <div role="alert" className="error" data-testid="request-form-error">{error}</div>}
      <button type="submit" data-testid="request-form-submit" disabled={busy || !origin || !destination}>{busy ? 'Создание…' : 'Создать заявку'}</button>
    </form>
  )
}
