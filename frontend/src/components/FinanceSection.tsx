import { FormEvent, useState } from 'react'
import { apiError } from '../api'
import { FinanceOverview, generateFinance, getFinance, holotapeUrl } from '../operationsApi'

const SUPPLY_LABELS: Record<string, string> = {
  WATER: 'Вода', FOOD: 'Еда', AMMUNITION: 'Боеприпасы', REPAIR_KIT: 'Ремкомплекты', MEDICAL: 'Медикаменты',
}

/** UC-21 и UC-22: финансовый отчёт по рейсу. */
export default function FinanceSection({ id }: { id: string }) {
  const [finance, setFinance] = useState<FinanceOverview | null>(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [feeAmount, setFeeAmount] = useState('')
  const [feeCurrency, setFeeCurrency] = useState('CAPS')
  const [prices, setPrices] = useState<Record<string, string>>({})
  const [rates, setRates] = useState<Record<string, string>>({})

  function load() {
    setBusy(true)
    setError('')
    getFinance(id).then(setFinance).catch((e) => setError(apiError(e, 'Не удалось загрузить данные отчёта')))
      .finally(() => setBusy(false))
  }

  async function build(e: FormEvent, replace: boolean) {
    e.preventDefault()
    setBusy(true)
    setError('')
    try {
      const next = await generateFinance(id, {
        deliveryFee: feeAmount === '' ? undefined : { amount: Number(feeAmount), currency: feeCurrency.trim().toUpperCase() },
        supplyPrices: Object.fromEntries(Object.entries(prices).filter(([, v]) => v !== '').map(([k, v]) => [k, Number(v)])),
        rates: Object.fromEntries(Object.entries(rates).filter(([, v]) => v !== '').map(([k, v]) => [k, Number(v)])),
        replace,
      })
      setFinance(next)
      // Сервер отвечает 200 и report=null, если не хватает данных (например, ставок команде).
      // Раньше в этом случае менялся только список «не хватает данных» выше формы, и клик
      // выглядел как «ничего не произошло». Показываем причину рядом с кнопкой явно.
      if (!next.report && next.missing.length > 0) {
        setError('Отчёт не сформирован — не хватает данных: ' + next.missing.join('; '))
      }
    } catch (err) {
      setError(apiError(err, 'Не удалось сформировать отчёт'))
    } finally {
      setBusy(false)
    }
  }

  const currencies = Array.from(new Set([...(finance?.tollCurrencies ?? []),
    ...(feeCurrency.trim().toUpperCase() !== 'CAPS' && feeCurrency.trim() !== '' ? [feeCurrency.trim().toUpperCase()] : [])]))

  return <section className="trip-section" data-testid="finance">
    <h3>Финансовый отчёт</h3>
    {finance?.report && <>
      <div className="registry-table"><table className="inner" data-testid="finance-report-table">
        <thead><tr><th>Статья</th><th>Исходная сумма</th><th>Курс</th><th>В крышках</th></tr></thead>
        <tbody>{finance.report.entries.map((entry, index) => <tr key={index} data-testid={`finance-entry-${index}`}>
          <td>{entry.label}</td><td>{entry.amount} {entry.currency}</td><td>{entry.rate ?? '—'}</td><td>{entry.caps ?? '—'}</td>
        </tr>)}</tbody>
      </table></div>
      <p data-testid="finance-total">Итог по рейсу · {finance.report.totalCaps} крышек · сформирован {finance.report.generatedAt}</p>
      <a href={holotapeUrl(id)} data-testid="finance-download" download>Скачать отчёт (.holo)</a>
    </>}
    {finance && finance.missing.length > 0 && <>
      <p data-testid="finance-missing-title">{finance.report ? 'Для пересчёта' : 'Отчёт ещё не сформирован. Для расчёта'} не хватает данных:</p>
      <ul data-testid="finance-missing">{finance.missing.map((item, index) => <li key={item} data-testid={`finance-missing-${index}`}>{item}</li>)}</ul>
    </>}
    {finance && finance.tolls.length > 0 && <ul data-testid="finance-tolls">{finance.tolls.map((toll) => <li key={toll.code} data-testid={`finance-toll-${toll.code}`}>{toll.name} · {
      toll.amount == null ? 'ожидает подтверждения' : `${toll.amount} ${toll.currency}`
    }</li>)}</ul>}
    {finance && <form data-testid="finance-form" onSubmit={(e) => build(e, !!finance.report)}>
      <label>Стоимость перевозки
        <input type="number" data-testid="finance-fee-amount" min={0} step="0.01" value={feeAmount} onChange={(e) => setFeeAmount(e.target.value)} />
      </label>
      <label>Валюта
        <input data-testid="finance-fee-currency" value={feeCurrency} maxLength={8} onChange={(e) => setFeeCurrency(e.target.value)} />
      </label>
      {finance.supplyKinds.map((kind) => <label key={kind}>Цена за единицу: {SUPPLY_LABELS[kind] ?? kind}, кр.
        <input type="number" data-testid={`finance-price-${kind}`} min={0} step="0.01" value={prices[kind] ?? ''}
               onChange={(e) => setPrices({ ...prices, [kind]: e.target.value })} />
      </label>)}
      {currencies.filter((c) => c !== 'CAPS').map((currency) => <label key={currency}>Курс {currency} → крышки
        <input type="number" data-testid={`finance-rate-${currency}`} min={0} step="0.0001" value={rates[currency] ?? ''}
               onChange={(e) => setRates({ ...rates, [currency]: e.target.value })} />
      </label>)}
      <button type="submit" data-testid="finance-submit" disabled={busy}>{finance.report ? 'Пересчитать и заменить отчёт' : 'Сформировать отчёт'}</button>
    </form>}
    <button type="button" data-testid="finance-load" disabled={busy} onClick={load}>{finance ? 'Обновить данные' : 'Проверить данные отчёта'}</button>
    {error && <p className="error" role="alert" data-testid="finance-error">{error}</p>}
  </section>
}
