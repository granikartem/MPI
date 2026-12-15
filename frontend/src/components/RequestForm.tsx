import { useState } from 'react'
import { apiError, CaravanRequest, Checkpoint, createRequest, RouteOption } from '../api'
import RouteFields, { routeDraft, selectedRoute, selectedSegments } from './RouteFields'

interface Props {
  organizationId: string
  routes: RouteOption[]
  checkpoints: Checkpoint[]
  onCreated: (request: CaravanRequest) => void
}

export default function RequestForm({ organizationId, routes, checkpoints, onCreated }: Props) {
  const [route, setRoute] = useState(() => routeDraft(routes, checkpoints))
  const [departureDate, setDepartureDate] = useState('2287-10-21')
  const [cargoDescription, setCargoDescription] = useState('')
  const [cargoValueCaps, setCargoValueCaps] = useState('5000')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const segments = selectedSegments(route, routes)
  const origin = checkpoints.find((point) => point.code === segments[0]?.fromCode)?.name ?? ''
  const destination = checkpoints.find((point) => point.code === segments[segments.length - 1]?.toCode)?.name ?? ''

  async function submit(e: React.FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const request = await createRequest({
        ...selectedRoute(route), organizationId, origin, destination, departureDate, cargoDescription,
        cargoValueCaps: Number(cargoValueCaps),
      })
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
      <RouteFields value={route} onChange={setRoute} routes={routes} points={checkpoints} testIdPrefix="request-form-route" />
      <p className="muted small" data-testid="request-form-path">Путь заявки · {origin || '—'} → {destination || '—'}</p>
      <label>
        Описание груза
        <input maxLength={2000} data-testid="request-form-cargo-description" value={cargoDescription} onChange={(e) => setCargoDescription(e.target.value)} />
      </label>
      <label>
        Ценность груза (крышек)
        <input type="number" data-testid="request-form-cargo-value" min={0} max={2147483647} step={1} required value={cargoValueCaps}
          onChange={(e) => setCargoValueCaps(e.target.value)} />
      </label>
      {error && <div role="alert" className="error" data-testid="request-form-error">{error}</div>}
      <button type="submit" data-testid="request-form-submit" disabled={busy || !origin || !destination}>{busy ? 'Создание…' : 'Создать заявку'}</button>
    </form>
  )
}
