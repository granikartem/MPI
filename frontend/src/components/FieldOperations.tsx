import { FormEvent, useState } from 'react'
import { apiError, CrewMember, CurrentUser } from '../api'
import { FieldQueue } from '../fieldQueue'
import {
  confirmToll, EventInput, FieldEvent, GateInput, getToll, IncidentType, Kind, Operations,
  RecoveryKind, requestRecovery, Severity, Toll,
} from '../operationsApi'

export const kindLabels: Record<Kind, string> = {
  LOADED: 'Загрузка завершена', DEPARTED: 'Выход на маршрут', CHECKPOINT: 'Контрольная точка',
  GATE: 'Прохождение КПП', INCIDENT: 'Инцидент',
}
export const severityLabels: Record<Severity, string> = {
  LOW: 'Низкая', MEDIUM: 'Средняя', HIGH: 'Высокая', CRITICAL: 'Критическая',
}
const incidentLabels: Record<IncidentType, string> = {
  ATTACK: 'Нападение', BREAKDOWN: 'Поломка', CARGO_LOSS: 'Потеря груза',
  INJURY: 'Травма сотрудника', WEATHER: 'Погодные условия', OTHER: 'Другое',
}
const recoveryLabels: Record<RecoveryKind, string> = {
  EVACUATION: 'Эвакуация', SUPPORT: 'Подмога', REDELIVERY: 'Повторная доставка',
}

function TollFields({ id, gates, selected, onCode, readOnlyCode, quote, setQuote, testIdPrefix }: {
  testIdPrefix: string
  id: string
  gates: Operations['gates']
  selected: string
  onCode?: (code: string) => void
  readOnlyCode?: boolean
  quote: Toll | null
  setQuote: (quote: Toll | null) => void
}) {
  const [busy, setBusy] = useState(false)
  const [warning, setWarning] = useState('')
  const tid = (name: string) => `${testIdPrefix}-${name}`

  function load() {
    setBusy(true)
    setWarning('')
    setQuote(null)
    getToll(id, selected).then(setQuote)
      .catch(() => setWarning('Данные NCR недоступны. Пошлина останется неподтверждённой.'))
      .finally(() => setBusy(false))
  }

  return <>
    {!readOnlyCode && <label>КПП <select data-testid={tid('gate')} required disabled={busy} value={selected} onChange={(e) => {
      onCode?.(e.target.value)
      setQuote(null)
      setWarning('')
    }}>
      <option value="">Выберите КПП</option>
      {gates.map((gate) => <option key={gate.code} value={gate.code}>{gate.name}</option>)}
    </select></label>}
    <button className="link" type="button" data-testid={tid('toll-load')} disabled={!selected || busy} onClick={load}>
      {busy ? 'Запрашиваем данные…' : 'Получить пошлину из NCR'}
    </button>
    {quote && <div className="trip-grid" key={`${quote.gateCode}:${quote.asOf}`}>
      <label>Фактическая пошлина <input data-testid={tid('toll-amount')} name="amount" required type="number" step={0.01} min={0} max={1000000000}
        defaultValue={quote.amount} /></label>
      <label>Исходная валюта <input data-testid={tid('toll-currency')} name="currency" defaultValue={quote.currency} maxLength={8} required
        pattern="[A-Z]{3,8}" /></label>
    </div>}
    <label>Номер квитанции <input data-testid={tid('receipt')} name="receipt" maxLength={2000} /></label>
    {quote && <p className="muted small" data-testid={tid('toll-source')}>{quote.name} · сведения NCR от {new Date(quote.asOf).toLocaleString('ru-RU')}</p>}
    {warning && <p role="status" data-testid={tid('toll-warning')}>{warning}</p>}
  </>
}

function gateInput(data: FormData, code: string, quote: Toll | null): GateInput {
  return {
    code, receipt: String(data.get('receipt') ?? ''),
    ...(quote ? { amount: Number(data.get('amount')), currency: String(data.get('currency')) } : {}),
  }
}

function FieldForm({ id, kind, nextPosition, gates, crew, save, cancel }: {
  id: string
  kind: Kind
  nextPosition?: number
  gates: Operations['gates']
  crew: CrewMember[]
  save: (event: EventInput) => void
  cancel: () => void
}) {
  const [coordinates, setCoordinates] = useState({ latitude: '', longitude: '' })
  const [gate, setGate] = useState('')
  const [quote, setQuote] = useState<Toll | null>(null)
  const [error, setError] = useState('')

  function locate() {
    if (!navigator.geolocation) {
      setError('Введите координаты вручную.')
      return
    }
    navigator.geolocation.getCurrentPosition(({ coords }) => {
      setCoordinates({ latitude: String(coords.latitude), longitude: String(coords.longitude) })
      setError('')
    }, () => setError('Введите координаты вручную.'), { timeout: 5000 })
  }

  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const data = new FormData(e.currentTarget)
    try {
      save({
        eventId: crypto.randomUUID(), kind, occurredAt: new Date().toISOString(),
        latitude: Number(coordinates.latitude), longitude: Number(coordinates.longitude),
        position: kind === 'CHECKPOINT' ? nextPosition : undefined,
        note: String(data.get('note') ?? ''),
        gate: kind === 'GATE' ? gateInput(data, gate, quote) : undefined,
        incident: kind === 'INCIDENT' ? {
          type: String(data.get('type')) as IncidentType,
          severity: String(data.get('severity')) as Severity,
          description: String(data.get('description')),
          participants: data.getAll('participants').map(String),
        } : undefined,
      })
    } catch (e) {
      setError(apiError(e, 'Не удалось сохранить событие на устройстве'))
    }
  }

  return <form data-testid="field-form" data-kind={kind} onSubmit={submit}>
    {kind === 'GATE' && <TollFields id={id} gates={gates} selected={gate} onCode={setGate}
      quote={quote} setQuote={setQuote} testIdPrefix="field-form" />}
    {kind === 'INCIDENT' && <>
      <label>Тип инцидента <select data-testid="field-form-incident-type" name="type" required defaultValue="">
        <option value="">Выберите тип</option>
        {Object.entries(incidentLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
      </select></label>
      <label>Тяжесть <select data-testid="field-form-incident-severity" name="severity" required defaultValue="">
        <option value="">Выберите тяжесть</option>
        {Object.entries(severityLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
      </select></label>
      <label>Описание <textarea data-testid="field-form-incident-description" name="description" required maxLength={2000}
        placeholder="Что произошло и как это сказалось на рейсе" /></label>
      <fieldset data-testid="field-form-incident-participants"><legend>Участники инцидента</legend>
        {crew.map((member) => <label className="check-row" key={member.userId}>
          <input type="checkbox" data-testid={`field-form-participant-${member.userId}`} name="participants" value={member.userId} />{member.name}
        </label>)}
      </fieldset>
    </>}
    <div className="trip-grid">
      <label>Широта <input type="number" data-testid="field-form-latitude" step="any" min={-90} max={90} required
        placeholder="Например, 35.7" value={coordinates.latitude}
        onFocus={(e) => e.currentTarget.select()}
        onChange={(e) => setCoordinates({ ...coordinates, latitude: e.target.value })} /></label>
      <label>Долгота <input type="number" data-testid="field-form-longitude" step="any" min={-180} max={180} required
        placeholder="Например, -115.2" value={coordinates.longitude}
        onFocus={(e) => e.currentTarget.select()}
        onChange={(e) => setCoordinates({ ...coordinates, longitude: e.target.value })} /></label>
    </div>
    <button type="button" className="link" data-testid="field-form-locate" onClick={locate}>Взять координаты устройства</button>
    {kind !== 'INCIDENT' && <label>Примечание <textarea data-testid="field-form-note" name="note" maxLength={2000} /></label>}
    <div className="trip-actions"><button data-testid="field-form-submit">Сохранить событие</button>
      <button type="button" className="link" data-testid="field-form-cancel" onClick={cancel}>Отмена</button></div>
    {error && <p role="alert" className="error" data-testid="field-form-error">{error}</p>}
  </form>
}

function FollowUp({ id, event, onChanged }: { id: string; event: FieldEvent; onChanged: () => void }) {
  const [quote, setQuote] = useState<Toll | null>(null)
  const [editing, setEditing] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const gate = event.gate
  const tid = (name: string) => `field-followup-${event.eventId}-${name}`

  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const data = new FormData(e.currentTarget)
    setError('')
    setBusy(true)
    const operation = gate ? confirmToll(id, event.eventId, gateInput(data, gate.code, quote))
      : requestRecovery(id, event.eventId, String(data.get('kind')) as RecoveryKind, String(data.get('detail')))
    operation.then(() => { setEditing(false); onChanged() })
      .catch((cause) => setError(apiError(cause, 'Не удалось сохранить изменения')))
      .finally(() => setBusy(false))
  }

  return editing ? <form data-testid={tid('form')} onSubmit={submit}>
    {gate ? <TollFields id={id} gates={[]} selected={gate.code} readOnlyCode quote={quote} setQuote={setQuote}
      testIdPrefix={`field-followup-${event.eventId}`} /> : <>
      <label>Вид помощи <select data-testid={tid('recovery-kind')} name="kind" required defaultValue="">
        <option value="">Выберите вид помощи</option>
        {Object.entries(recoveryLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
      </select></label>
      <label>Что требуется <textarea data-testid={tid('recovery-detail')} name="detail" required maxLength={2000} /></label>
    </>}
    <div className="trip-actions"><button data-testid={tid('submit')} disabled={busy || (!!gate && !quote)}>Подтвердить</button>
      <button type="button" className="link" data-testid={tid('cancel')} disabled={busy} onClick={() => setEditing(false)}>Отмена</button></div>
    {error && <p role="alert" className="error" data-testid={tid('error')}>{error}</p>}
  </form> : <button type="button" className="link" data-testid={tid('open')} onClick={() => setEditing(true)}>
    {gate ? 'Уточнить пошлину' : 'Запросить помощь'}
  </button>
}

export default function FieldOperations({ id, status, operations, crew, user, queue, onChanged }: {
  id: string
  status: string
  operations: Operations
  crew: CrewMember[]
  user: CurrentUser
  queue: FieldQueue
  onChanged: () => void
}) {
  const [editor, setEditor] = useState<Kind | null>(null)
  const assigned = crew.some((member) => member.active && member.role === user.role && member.userId === user.userId)
  const master = assigned && user.role === 'CARAVAN_MASTER'
  const entries = queue.entries.filter((entry) => entry.requestId === id)
  const loaded = operations.events.some((event) => event.kind === 'LOADED')
    || entries.some((entry) => entry.input.kind === 'LOADED' && !entry.error)
  const departing = entries.some((entry) => entry.input.kind === 'DEPARTED' && !entry.error)
  const moving = status === 'EN_ROUTE' || departing
  const pointsDone = new Set(operations.events.filter((event) => event.point).map((event) => event.point?.position))
  for (const entry of entries) {
    if (entry.input.kind === 'CHECKPOINT' && !entry.error) pointsDone.add(entry.input.position)
  }
  const next = operations.points.find((point) => !pointsDone.has(point.position))
  const gates = operations.gates.filter((gate) =>
    !operations.events.some((event) => event.gate?.code === gate.code)
    && !entries.some((entry) => entry.input.gate?.code === gate.code && !entry.error))
  const labels = new Map(crew.map((member) => [member.userId, member.name]))

  return <section className="trip-section" data-testid="field">
    <h3>Этапы рейса и полевой журнал</h3>
    {operations.points.length > 0 && <div className="registry-table"><table className="inner" data-testid="field-points">
      <thead><tr><th>Этап</th><th>Контрольная точка</th><th>Отметка</th></tr></thead>
      <tbody>{operations.points.map((point) => {
        const event = operations.events.find((item) => item.point?.position === point.position)
        return <tr key={point.position} data-testid={`field-point-${point.position}`}><td>{point.position}</td><td>{point.name}</td>
          <td data-testid={`field-point-${point.position}-mark`}>{event ? new Date(event.occurredAt).toLocaleString('ru-RU') : pointsDone.has(point.position)
            ? 'В очереди' : point.position === next?.position ? 'Следующая' : '—'}</td></tr>
      })}</tbody>
    </table></div>}
    <div className="trip-actions" data-testid="field-actions">
      {master && status === 'READY' && !loaded && <button type="button" data-testid="field-action-loaded" onClick={() => setEditor('LOADED')}>Отметить загрузку</button>}
      {master && status === 'READY' && loaded && !departing && <button type="button" data-testid="field-action-departed" onClick={() => setEditor('DEPARTED')}>Отметить выход</button>}
      {master && moving && next && <button type="button" data-testid="field-action-checkpoint" onClick={() => setEditor('CHECKPOINT')}>Отметить {next.name}</button>}
      {master && moving && gates.length > 0 && <button type="button" data-testid="field-action-gate" onClick={() => setEditor('GATE')}>Отметить КПП</button>}
      {assigned && (moving || status === 'DELAYED') && <button type="button" data-testid="field-action-incident" onClick={() => setEditor('INCIDENT')}>Сообщить об инциденте</button>}
    </div>
    {editor && <>
      <h4 data-testid="field-form-title">{kindLabels[editor]}{editor === 'CHECKPOINT' && next ? ` · ${next.name}` : ''}</h4>
      <FieldForm key={editor} id={id} kind={editor} nextPosition={next?.position} gates={gates} crew={crew}
        save={(event) => { queue.enqueue(id, event); setEditor(null) }} cancel={() => setEditor(null)} />
    </>}
    {entries.map((entry) => <div key={entry.input.eventId} role="status" data-testid={`field-queue-${entry.input.eventId}`}>
      {kindLabels[entry.input.kind]} · {entry.error ?? 'ожидает синхронизации'}
      {entry.error && <div className="trip-actions">
        <button type="button" className="link" data-testid={`field-queue-${entry.input.eventId}-retry`} onClick={() => queue.retry(entry)}>Повторить отправку</button>
        <button type="button" className="link" data-testid={`field-queue-${entry.input.eventId}-discard`} onClick={() => queue.discard(entry)}>Удалить отклонённое событие</button>
      </div>}
    </div>)}
    {operations.events.map((event) => {
      const recovery = operations.recoveries.find((item) => item.incidentId === event.eventId)
      return <div className="trip-section" key={event.eventId} data-testid={`field-event-${event.eventId}`} data-kind={event.kind}>
        <strong data-testid={`field-event-${event.eventId}-title`}>{kindLabels[event.kind]}{event.point && ` · ${event.point.name}`}</strong>
        <p className="muted small" data-testid={`field-event-${event.eventId}-meta`}>{new Date(event.occurredAt).toLocaleString('ru-RU')} · {event.actorName}
          {' · '}{event.latitude}, {event.longitude}</p>
        {event.note && <p data-testid={`field-event-${event.eventId}-note`}>{event.note}</p>}
        {event.gate && <p data-testid={`field-event-${event.eventId}-gate`}>{event.gate.name} · {event.gate.amount == null
          ? 'пошлина ожидает подтверждения' : `${event.gate.amount} ${event.gate.currency}`}
          {event.gate.receipt && ` · квитанция ${event.gate.receipt}`}</p>}
        {event.incident && <>
          <p data-testid={`field-event-${event.eventId}-incident`}>{incidentLabels[event.incident.type]} · {severityLabels[event.incident.severity]}</p>
          <p data-testid={`field-event-${event.eventId}-description`}>{event.incident.description}</p>
          {!!event.incident.participants.length && <p data-testid={`field-event-${event.eventId}-participants`}>Участники · {
            event.incident.participants.map((participant) => labels.get(participant) ?? participant).join(', ')
          }</p>}
        </>}
        {recovery && <p data-testid={`field-event-${event.eventId}-recovery`}>Запрошена помощь · {recoveryLabels[recovery.kind]} · {recovery.detail} · {recovery.actorName}</p>}
        {((event.gate && event.gate.amount == null && master)
          || (event.incident && !recovery && (master || user.role === 'DISPATCHER'))) &&
          <FollowUp id={id} event={event} onChanged={onChanged} />}
      </div>
    })}
  </section>
}
