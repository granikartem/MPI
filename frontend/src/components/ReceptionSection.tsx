import { FormEvent, useState } from 'react'
import { apiError, Delivery, Manifest } from '../api'
import { Reception, receiveTrip } from '../operationsApi'

export default function ReceptionSection({ id, manifest, delivery, reception, mayReceive, master, onChanged }: {
  id: string
  manifest: Manifest | null
  delivery: Delivery | null
  reception: Reception | null
  mayReceive: boolean
  master: boolean
  onChanged: () => void
}) {
  const [quantities, setQuantities] = useState<string[] | null>(null)
  const [sealCode, setSealCode] = useState('')
  const [sealIntact, setSealIntact] = useState('')
  const [note, setNote] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    if (!quantities) return
    setBusy(true)
    setError('')
    const form = new FormData(e.currentTarget)
    receiveTrip(id, {
      quantities: quantities.map(Number), sealCode, sealIntact: sealIntact === 'yes', note,
      noReceivingWarehouseKeeper: form.has('noReceivingWarehouseKeeper'),
    })
      .then(() => { setQuantities(null); onChanged() })
      .catch((cause) => setError(apiError(cause, 'Не удалось сохранить приёмку')))
      .finally(() => setBusy(false))
  }

  const discrepancy = !!delivery && (sealCode !== delivery.sealCode || sealIntact === 'no'
    || !delivery.sealIntact || !delivery.sealMatches
    || quantities?.some((value, i) => value !== '' && Number(value) !== manifest?.items[i].quantity))

  return <section className="trip-section" data-testid="reception">
    <h3>Сверка манифеста</h3>
    {reception ? <>
      <p data-testid="reception-result">{reception.matches ? 'Совпадение' : 'Расхождение'} · {reception.actorName}
        {' · '}{new Date(reception.receivedAt).toLocaleString('ru-RU')}</p>
      <p data-testid="reception-seal">Пломба {reception.sealCode} · {reception.sealIntact ? 'целая' : 'повреждена'}</p>
      {reception.noReceivingWarehouseKeeper && <p data-testid="reception-no-keeper">Приёмку выполнил караван-мастер в отсутствие кладовщика.</p>}
      <div className="registry-table"><table className="inner" data-testid="reception-table">
        <thead><tr><th>Позиция</th><th>По манифесту</th><th>Принято</th><th>Расхождение</th></tr></thead>
        <tbody>{reception.lines.map((line) => <tr key={line.position} data-testid={`reception-line-${line.position}`}>
          <td>{line.name}</td><td>{line.expected} {line.unit}</td><td>{line.received} {line.unit}</td>
          <td>{line.received - line.expected || '—'}</td>
        </tr>)}</tbody>
      </table></div>
      {reception.note && <p data-testid="reception-note-text">{reception.note}</p>}
    </> : quantities && manifest ? <form data-testid="reception-form" onSubmit={submit}>
      <div className="registry-table"><table className="inner" data-testid="reception-form-table">
        <thead><tr><th>Позиция</th><th>По манифесту</th><th>Принято</th><th>Расхождение</th></tr></thead>
        <tbody>{manifest.items.map((item, index) => <tr key={index} data-testid={`reception-item-${index}`}>
          <td>{item.name}</td><td>{item.quantity} {item.unit}</td>
          <td><input aria-label={`Принято: ${item.name}`} data-testid={`reception-item-${index}-received`} required type="number" step={1} min={0} max={2147483647}
            value={quantities[index]} onChange={(e) => setQuantities(quantities.map((value, i) =>
              i === index ? e.target.value : value))} /></td>
          <td data-testid={`reception-item-${index}-diff`}>{quantities[index] === '' ? '—' : Number(quantities[index]) - item.quantity || '—'}</td>
        </tr>)}</tbody>
      </table></div>
      <label>Номер пломбы <input data-testid="reception-seal-code" required maxLength={64} value={sealCode} onChange={(e) => setSealCode(e.target.value)} /></label>
      <label>Состояние пломбы <select data-testid="reception-seal-intact" required value={sealIntact} onChange={(e) => setSealIntact(e.target.value)}>
        <option value="">Выберите состояние</option><option value="yes">Целая</option><option value="no">Повреждена</option>
      </select></label>
      <label>{discrepancy ? 'Причина расхождения' : 'Примечание'} <textarea data-testid="reception-note" maxLength={2000}
        required={discrepancy} value={note} onChange={(e) => setNote(e.target.value)} /></label>
      {master && <>
        <label className="check-row"><input type="checkbox" data-testid="reception-no-keeper-check" required name="noReceivingWarehouseKeeper" />
          На принимающей стороне нет кладовщика
        </label>
        <p className="muted small" data-testid="reception-no-keeper-hint">
          Отметьте, только если кладовщика на приёмке нет: тогда приёмку выполняет назначенный караван-мастер.
          Если кладовщик есть — приёмку проводит он со своей учётной записи (флажок ему не показывается).
        </p>
      </>}
      <div className="trip-actions">
        <button data-testid="reception-submit" disabled={busy}>Завершить приёмку</button>
        <button type="button" className="link" data-testid="reception-cancel" disabled={busy} onClick={() => { setQuantities(null); setError('') }}>Отмена</button>
      </div>
    </form> : mayReceive && manifest && delivery ? <button type="button" data-testid="reception-start" onClick={() => {
      setQuantities(manifest.items.map((item) => String(item.quantity)))
      setSealCode(delivery.sealCode)
      setSealIntact('')
      setNote('')
    }}>Начать сверку</button> : <p className="muted small" data-testid="reception-empty">Результат приёмки пока отсутствует.</p>}
    {error && <p className="error" role="alert" data-testid="reception-error">{error}</p>}
  </section>
}
