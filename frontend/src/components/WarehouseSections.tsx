import { useState } from 'react'
import {
  apiError, Manifest, receiveSupplies, reserveSupplies, saveManifest, SupplyBalance, SupplyKind,
} from '../api'

const SUPPLIES: Record<SupplyKind, string> = {
  WATER: 'Вода',
  FOOD: 'Еда',
  AMMUNITION: 'Боеприпасы',
  REPAIR_KIT: 'Ремкомплекты',
  MEDICAL: 'Медприпасы',
}

/** Черновик позиции манифеста: количество — текст, чтобы введённый «0» не исчезал. */
interface ManifestItemDraft {
  name: string
  quantity: string
  unit: string
  packaging: string
  sealCode: string
}

interface ManifestDraft {
  items: ManifestItemDraft[]
  note: string
}

const EMPTY_ITEM: ManifestItemDraft = { name: '', quantity: '1', unit: 'шт.', packaging: '', sealCode: '' }

function manifestDraft(manifest: Manifest): ManifestDraft {
  return {
    note: manifest.note,
    items: manifest.items.map((item) => ({ ...item, quantity: String(item.quantity) })),
  }
}

export function ManifestSection({ id, manifest, mayEdit, onSaved }: {
  id: string
  manifest: Manifest | null
  mayEdit: boolean
  onSaved: () => void
}) {
  const [draft, setDraft] = useState<ManifestDraft | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  function change(index: number, patch: Partial<ManifestItemDraft>) {
    setDraft((old) => old && ({ ...old, items: old.items.map((item, i) => i === index ? { ...item, ...patch } : item) }))
  }

  async function submit(e: React.FormEvent) {
    e.preventDefault()
    if (!draft) return
    setBusy(true)
    setError(null)
    try {
      await saveManifest(id, {
        note: draft.note,
        items: draft.items.map((item) => ({
          name: item.name, quantity: Number(item.quantity), unit: item.unit,
          packaging: item.packaging, sealCode: item.sealCode,
        })),
      })
      setDraft(null)
      onSaved()
    } catch (e) {
      setError(apiError(e, 'Не удалось сохранить манифест'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="trip-section" data-testid="manifest">
      <h3>Груз-манифест</h3>
      {draft ? (
        <form data-testid="manifest-form" onSubmit={submit}>
          {draft.items.map((item, i) => (
            <fieldset key={i} className="trip-grid" data-testid={`manifest-item-${i}`} disabled={busy}>
              <legend>Позиция {i + 1}</legend>
              <label>Наименование <input data-testid={`manifest-item-${i}-name`} required maxLength={255} placeholder="Например, Ящики с консервами" value={item.name} onChange={(e) => change(i, { name: e.target.value })} /></label>
              <label>Количество <input type="number" data-testid={`manifest-item-${i}-quantity`} min={1} max={2147483647} step={1} required placeholder="Например, 12" value={item.quantity}
                onFocus={(e) => e.currentTarget.select()}
                onChange={(e) => change(i, { quantity: e.target.value })} /></label>
              <label>Единица <input data-testid={`manifest-item-${i}-unit`} required maxLength={32} placeholder="шт., л, ящик" value={item.unit} onChange={(e) => change(i, { unit: e.target.value })} /></label>
              <label>Упаковка <input data-testid={`manifest-item-${i}-packaging`} required maxLength={255} placeholder="Например, ящик" value={item.packaging} onChange={(e) => change(i, { packaging: e.target.value })} /></label>
              <label>Номер пломбы <input data-testid={`manifest-item-${i}-seal`} required maxLength={64} placeholder="Например, SEAL-001" value={item.sealCode} onChange={(e) => change(i, { sealCode: e.target.value })} /></label>
              <button type="button" className="link" data-testid={`manifest-item-${i}-remove`} disabled={draft.items.length === 1}
                onClick={() => setDraft({ ...draft, items: draft.items.filter((_, n) => n !== i) })}>Удалить позицию</button>
            </fieldset>
          ))}
          <button type="button" className="link" data-testid="manifest-item-add" disabled={busy}
            onClick={() => setDraft({ ...draft, items: [...draft.items, { ...EMPTY_ITEM }] })}>+ позиция</button>
          <label>Примечание к приёмке <textarea data-testid="manifest-note" maxLength={2000} value={draft.note}
            onChange={(e) => setDraft({ ...draft, note: e.target.value })} /></label>
          <div className="trip-actions">
            <button type="submit" data-testid="manifest-save" disabled={busy}>Сохранить манифест</button>
            <button type="button" className="link" data-testid="manifest-cancel" disabled={busy} onClick={() => { setDraft(null); setError(null) }}>Отмена</button>
          </div>
        </form>
      ) : (
        <>
          {manifest ? (
            <>
              <div className="registry-table"><table className="inner" data-testid="manifest-table">
                <thead><tr><th>Позиция</th><th>Количество</th><th>Упаковка</th><th>Пломба</th></tr></thead>
                <tbody>{manifest.items.map((item, i) => <tr key={i} data-testid={`manifest-row-${i}`}>
                  <td data-testid={`manifest-row-${i}-name`}>{item.name}</td><td data-testid={`manifest-row-${i}-quantity`}>{item.quantity} {item.unit}</td><td data-testid={`manifest-row-${i}-packaging`}>{item.packaging}</td><td data-testid={`manifest-row-${i}-seal`}>{item.sealCode}</td>
                </tr>)}</tbody>
              </table></div>
              {manifest.note && <p className="muted small" data-testid="manifest-note-text">{manifest.note}</p>}
            </>
          ) : <p className="muted small" data-testid="manifest-empty">Манифест пока не создан.</p>}
          {mayEdit && <button type="button" data-testid="manifest-edit" onClick={() => setDraft(manifest ? manifestDraft(manifest) : { items: [{ ...EMPTY_ITEM }], note: '' })}>
            {manifest ? 'Редактировать манифест' : 'Создать манифест'}
          </button>}
        </>
      )}
      {error && <div role="alert" className="error" data-testid="manifest-error">{error}</div>}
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
    <section className="trip-section" data-testid="supplies">
      <h3>Припасы</h3>
      <form data-testid="supplies-form" onSubmit={(e) => submit(e, () => reserveSupplies(id,
        supplies.map((s) => ({ kind: s.kind, quantity: Number(draft?.[s.kind] ?? 0) }))), () => setDraft(null))}>
        <table className="inner" data-testid="supplies-table">
          <thead><tr><th>Категория</th><th>В резерве</th>{warehouse && <th>На складе свободно</th>}{draft && <th>Новый резерв</th>}</tr></thead>
          <tbody>{supplies.map((s) => (
            <tr key={s.kind} data-testid={`supplies-row-${s.kind}`}>
              <td>{SUPPLIES[s.kind]}</td><td data-testid={`supplies-reserved-${s.kind}`}>{s.reserved}</td>{warehouse && <td data-testid={`supplies-available-${s.kind}`}>{s.available}</td>}
              {draft && <td><input data-testid={`supplies-reserve-${s.kind}`} aria-label={`Резерв · ${SUPPLIES[s.kind]}`} type="number" min={0}
                max={2147483647} step={1} value={draft[s.kind]} required
                onChange={(e) => setDraft({ ...draft, [s.kind]: e.target.value })} /></td>}
            </tr>
          ))}</tbody>
        </table>
        {draft && <div className="trip-actions">
          <button type="submit" data-testid="supplies-save" disabled={busy}>Сохранить резерв</button>
          <button type="button" className="link" data-testid="supplies-cancel" disabled={busy} onClick={() => { setDraft(null); setError(null) }}>Отмена</button>
        </div>}
      </form>
      {mayEdit && !draft && <button type="button" data-testid="supplies-edit" onClick={() => setDraft(Object.fromEntries(
        supplies.map((s) => [s.kind, String(s.reserved)])))}>Зарезервировать припасы</button>}
      {warehouse && <details data-testid="supplies-receipt">
        <summary data-testid="supplies-receipt-toggle">Приход на склад</summary>
        <form className="trip-actions" data-testid="supplies-receipt-form" onSubmit={(e) => submit(e, () => receiveSupplies(id,
          { kind, quantity: Number(received) }), () => setReceived(''))}>
          <label>Категория <select data-testid="supplies-receipt-kind" value={kind} onChange={(e) => setKind(e.target.value as SupplyKind)}>
            {Object.entries(SUPPLIES).map(([key, title]) => <option key={key} value={key}>{title}</option>)}
          </select></label>
          <label>Количество <input type="number" data-testid="supplies-receipt-quantity" min={1} max={2147483647} step={1} required value={received}
            onChange={(e) => setReceived(e.target.value)} /></label>
          <button type="submit" data-testid="supplies-receipt-submit" disabled={busy}>Принять</button>
        </form>
      </details>}
      {error && <div role="alert" className="error" data-testid="supplies-error">{error}</div>}
    </section>
  )
}
