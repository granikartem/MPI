import { useState } from 'react'
import {
  apiError, CargoItem, Manifest, receiveSupplies, reserveSupplies, saveManifest, SupplyBalance, SupplyKind,
} from '../api'

const SUPPLIES: Record<SupplyKind, string> = {
  WATER: 'Вода',
  FOOD: 'Еда',
  AMMUNITION: 'Боеприпасы',
  REPAIR_KIT: 'Ремкомплекты',
  MEDICAL: 'Медприпасы',
}

const EMPTY_ITEM: CargoItem = { name: '', quantity: 1, unit: 'шт.', packaging: '', sealCode: '' }

export function ManifestSection({ id, manifest, mayEdit, onSaved }: {
  id: string
  manifest: Manifest | null
  mayEdit: boolean
  onSaved: () => void
}) {
  const [draft, setDraft] = useState<Manifest | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  function change(index: number, patch: Partial<CargoItem>) {
    setDraft((old) => old && ({ ...old, items: old.items.map((item, i) => i === index ? { ...item, ...patch } : item) }))
  }

  async function submit(e: React.FormEvent) {
    e.preventDefault()
    if (!draft) return
    setBusy(true)
    setError(null)
    try {
      await saveManifest(id, draft)
      setDraft(null)
      onSaved()
    } catch (e) {
      setError(apiError(e, 'Не удалось сохранить манифест'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="trip-section">
      <h3>Груз-манифест</h3>
      {draft ? (
        <form onSubmit={submit}>
          {draft.items.map((item, i) => (
            <fieldset key={i} className="trip-grid" disabled={busy}>
              <legend>Позиция {i + 1}</legend>
              <label>Наименование <input required maxLength={255} value={item.name} onChange={(e) => change(i, { name: e.target.value })} /></label>
              <label>Количество <input type="number" min={1} max={2147483647} step={1} required value={item.quantity || ''}
                onChange={(e) => change(i, { quantity: Number(e.target.value) })} /></label>
              <label>Единица <input required maxLength={32} value={item.unit} onChange={(e) => change(i, { unit: e.target.value })} /></label>
              <label>Упаковка <input required maxLength={255} value={item.packaging} onChange={(e) => change(i, { packaging: e.target.value })} /></label>
              <label>Номер пломбы <input required maxLength={64} value={item.sealCode} onChange={(e) => change(i, { sealCode: e.target.value })} /></label>
              <button type="button" className="link" disabled={draft.items.length === 1}
                onClick={() => setDraft({ ...draft, items: draft.items.filter((_, n) => n !== i) })}>Удалить позицию</button>
            </fieldset>
          ))}
          <button type="button" className="link" disabled={busy}
            onClick={() => setDraft({ ...draft, items: [...draft.items, EMPTY_ITEM] })}>+ позиция</button>
          <label>Примечание к приёмке <textarea maxLength={2000} value={draft.note}
            onChange={(e) => setDraft({ ...draft, note: e.target.value })} /></label>
          <div className="trip-actions">
            <button type="submit" disabled={busy}>Сохранить манифест</button>
            <button type="button" className="link" disabled={busy} onClick={() => { setDraft(null); setError(null) }}>Отмена</button>
          </div>
        </form>
      ) : (
        <>
          {manifest ? (
            <>
              <div className="registry-table"><table className="inner">
                <thead><tr><th>Позиция</th><th>Количество</th><th>Упаковка</th><th>Пломба</th></tr></thead>
                <tbody>{manifest.items.map((item, i) => <tr key={i}>
                  <td>{item.name}</td><td>{item.quantity} {item.unit}</td><td>{item.packaging}</td><td>{item.sealCode}</td>
                </tr>)}</tbody>
              </table></div>
              {manifest.note && <p className="muted small">{manifest.note}</p>}
            </>
          ) : <p className="muted small">Манифест пока не создан.</p>}
          {mayEdit && <button type="button" onClick={() => setDraft(manifest ?? { items: [EMPTY_ITEM], note: '' })}>
            {manifest ? 'Редактировать манифест' : 'Создать манифест'}
          </button>}
        </>
      )}
      {error && <div role="alert" className="error">{error}</div>}
    </section>
  )
}

export function SuppliesSection({ id, supplies, warehouse, mayEdit, onSaved }: {
  id: string
  supplies: SupplyBalance[]
  warehouse: boolean
  mayEdit: boolean
  onSaved: () => void
}) {
  const [draft, setDraft] = useState<Record<string, string> | null>(null)
  const [kind, setKind] = useState<SupplyKind>('WATER')
  const [received, setReceived] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function submit(e: React.FormEvent, operation: () => Promise<unknown>, done: () => void) {
    e.preventDefault()
    setError(null)
    setBusy(true)
    try {
      await operation()
      done()
      onSaved()
    } catch (e) {
      setError(apiError(e, 'Не удалось сохранить припасы'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="trip-section">
      <h3>Припасы</h3>
      <form onSubmit={(e) => submit(e, () => reserveSupplies(id,
        supplies.map((s) => ({ kind: s.kind, quantity: Number(draft?.[s.kind] ?? 0) }))), () => setDraft(null))}>
        <table className="inner">
          <thead><tr><th>Категория</th><th>В резерве</th>{warehouse && <th>На складе свободно</th>}{draft && <th>Новый резерв</th>}</tr></thead>
          <tbody>{supplies.map((s) => (
            <tr key={s.kind}>
              <td>{SUPPLIES[s.kind]}</td><td>{s.reserved}</td>{warehouse && <td>{s.available}</td>}
              {draft && <td><input aria-label={`Резерв · ${SUPPLIES[s.kind]}`} type="number" min={0}
                max={2147483647} step={1} value={draft[s.kind]} required
                onChange={(e) => setDraft({ ...draft, [s.kind]: e.target.value })} /></td>}
            </tr>
          ))}</tbody>
        </table>
        {draft && <div className="trip-actions">
          <button type="submit" disabled={busy}>Сохранить резерв</button>
          <button type="button" className="link" disabled={busy} onClick={() => { setDraft(null); setError(null) }}>Отмена</button>
        </div>}
      </form>
      {mayEdit && !draft && <button type="button" onClick={() => setDraft(Object.fromEntries(
        supplies.map((s) => [s.kind, String(s.reserved)])))}>Зарезервировать припасы</button>}
      {warehouse && <details>
        <summary>Приход на склад</summary>
        <form className="trip-actions" onSubmit={(e) => submit(e, () => receiveSupplies(id,
          { kind, quantity: Number(received) }), () => setReceived(''))}>
          <label>Категория <select value={kind} onChange={(e) => setKind(e.target.value as SupplyKind)}>
            {Object.entries(SUPPLIES).map(([key, title]) => <option key={key} value={key}>{title}</option>)}
          </select></label>
          <label>Количество <input type="number" min={1} max={2147483647} step={1} required value={received}
            onChange={(e) => setReceived(e.target.value)} /></label>
          <button type="submit" disabled={busy}>Принять</button>
        </form>
      </details>}
      {error && <div role="alert" className="error">{error}</div>}
    </section>
  )
}
