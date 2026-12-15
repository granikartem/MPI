import { useState } from 'react'
import { apiError, Delivery, Manifest } from '../api'
import { DeliveryQueue } from '../deliveryQueue'

export default function DeliverySection({ id, manifest, delivery, mayConfirm, queue }: {
  id: string
  manifest: Manifest | null
  delivery: Delivery | null
  mayConfirm: boolean
  queue: DeliveryQueue
}) {
  const [editing, setEditing] = useState(false)
  const [sealCode, setSealCode] = useState('')
  const [intact, setIntact] = useState('')
  const [recipient, setRecipient] = useState('')
  const [note, setNote] = useState('')
  const [latitude, setLatitude] = useState('')
  const [longitude, setLongitude] = useState('')
  const [confirmed, setConfirmed] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const pending = queue.entries.find((entry) => entry.requestId === id)

  function locate() {
    if (!navigator.geolocation) {
      setError('Геолокация недоступна. Введите координаты вручную.')
      return
    }
    navigator.geolocation.getCurrentPosition(({ coords }) => {
      setLatitude(String(coords.latitude))
      setLongitude(String(coords.longitude))
      setError(null)
    }, () => setError('Не удалось получить координаты. Введите их вручную.'), { timeout: 5000 })
  }

  function submit(e: React.FormEvent) {
    e.preventDefault()
    setError(null)
    try {
      queue.enqueue({ requestId: id, data: {
        eventId: crypto.randomUUID(), sealCode, sealIntact: intact === 'yes', recipient, note,
        deliveredAt: new Date().toISOString(), latitude: Number(latitude), longitude: Number(longitude),
      } })
      setEditing(false)
      setConfirmed(false)
    } catch (e) {
      setError(apiError(e, 'Не удалось сохранить подтверждение на этом устройстве'))
    }
  }

  return (
    <section className="trip-section" data-testid="delivery">
      <h3>Доставка</h3>
      {delivery ? (
        <div data-testid="delivery-result">
          <p data-testid="delivery-recipient">Получатель · {delivery.recipient}</p>
          <p data-testid="delivery-seal">Пломба {delivery.sealCode} · {delivery.sealIntact ? 'целая' : 'повреждена'}
            {!delivery.sealMatches && ' · номер отличается от манифеста'}</p>
          <p className="muted small" data-testid="delivery-place">{new Date(delivery.deliveredAt).toLocaleString('ru-RU')} · {delivery.latitude}, {delivery.longitude}</p>
          {delivery.note && <p data-testid="delivery-note-text">{delivery.note}</p>}
        </div>
      ) : pending ? (
        <>
          <p role="status" data-testid="delivery-pending">{pending.error ? `Подтверждение отклонено. ${pending.error}`
            : 'Подтверждение сохранено на устройстве. Статус изменится после отправки на сервер.'}</p>
          {pending.error && <div className="trip-actions">
            <button type="button" data-testid="delivery-retry" onClick={() => queue.retry(pending)}>Повторить отправку</button>
            <button className="link" type="button" data-testid="delivery-discard" onClick={() => queue.discard(pending)}>Удалить отклонённое подтверждение</button>
          </div>}
        </>
      ) : mayConfirm && editing ? (
        <form data-testid="delivery-form" onSubmit={submit}>
          <label>Номер пломбы <input data-testid="delivery-seal-code" list="trip-seals" maxLength={64} required value={sealCode}
            onChange={(e) => setSealCode(e.target.value)} /></label>
          <datalist id="trip-seals">{[...new Set(manifest?.items.map((item) => item.sealCode))].map((seal) =>
            <option key={seal} value={seal} />)}</datalist>
          <label>Состояние пломбы <select aria-label="Состояние пломбы" data-testid="delivery-seal-intact" required value={intact} onChange={(e) => setIntact(e.target.value)}>
            <option value="">Выберите состояние</option><option value="yes">Целая</option><option value="no">Повреждена</option>
          </select></label>
          <label>Получатель <input data-testid="delivery-recipient-input" required maxLength={255} value={recipient} onChange={(e) => setRecipient(e.target.value)} /></label>
          <div className="trip-grid">
            <label>Широта <input type="number" data-testid="delivery-latitude" step="any" min={-90} max={90} required value={latitude}
              onChange={(e) => setLatitude(e.target.value)} /></label>
            <label>Долгота <input type="number" data-testid="delivery-longitude" step="any" min={-180} max={180} required value={longitude}
              onChange={(e) => setLongitude(e.target.value)} /></label>
          </div>
          <button type="button" className="link" data-testid="delivery-locate" onClick={locate}>Взять координаты устройства</button>
          <label>Примечание <textarea data-testid="delivery-note" maxLength={2000} value={note} onChange={(e) => setNote(e.target.value)} /></label>
          <label className="check-row"><input type="checkbox" data-testid="delivery-confirmed" required checked={confirmed}
            onChange={(e) => setConfirmed(e.target.checked)} />Груз передан получателю</label>
          <div className="trip-actions">
            <button type="submit" data-testid="delivery-submit">Подтвердить доставку</button>
            <button type="button" className="link" data-testid="delivery-cancel" onClick={() => { setEditing(false); setConfirmed(false); setError(null) }}>Отмена</button>
          </div>
        </form>
      ) : mayConfirm ? (
        <button type="button" data-testid="delivery-start" disabled={!manifest} onClick={() => setEditing(true)}>Подтвердить доставку</button>
      ) : <p className="muted small" data-testid="delivery-empty">Подтверждение доставки пока отсутствует.</p>}
      {mayConfirm && !manifest && <p className="muted small" data-testid="delivery-needs-manifest">Для подтверждения нужен груз-манифест с пломбой.</p>}
      {error && <div role="alert" className="error" data-testid="delivery-error">{error}</div>}
    </section>
  )
}
