import { useState } from 'react'
import { apiError } from '../api'
import { getFinance, holotapeUrl } from '../operationsApi'

export default function FinanceSection({ id }: { id: string }) {
  const [finance, setFinance] = useState<Awaited<ReturnType<typeof getFinance>> | null>(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  function load() {
    setBusy(true)
    setError('')
    getFinance(id).then(setFinance).catch((e) => setError(apiError(e, 'Не удалось загрузить данные отчёта')))
      .finally(() => setBusy(false))
  }

  return <section className="trip-section">
    <h3>Финансовый отчёт</h3>
    {finance?.report ? <>
      <div className="registry-table"><table className="inner">
        <thead><tr><th>Статья</th><th>Исходная сумма</th><th>Курс</th><th>В крышках</th></tr></thead>
        <tbody>{finance.report.entries.map((entry, index) => <tr key={index}>
          <td>{entry.label}</td><td>{entry.amount} {entry.currency}</td><td>{entry.rate}</td><td>{entry.caps}</td>
        </tr>)}</tbody>
      </table></div>
      <p>Итог по рейсу · {finance.report.totalCaps} крышек</p>
      <a href={holotapeUrl(id)} download>Скачать отчёт (.holo)</a>
    </> : finance && <>
      <p>Отчёт ещё не сформирован. Для расчёта нужны следующие данные.</p>
      <ul>{finance.missing.map((item) => <li key={item}>{item}</li>)}</ul>
      {finance.tolls.length > 0 && <ul>{finance.tolls.map((toll) => <li key={toll.code}>{toll.name} · {
        toll.amount == null ? 'ожидает подтверждения' : `${toll.amount} ${toll.currency}`
      }</li>)}</ul>}
    </>}
    <button type="button" disabled={busy} onClick={load}>{finance ? 'Обновить данные' : 'Проверить данные отчёта'}</button>
    {error && <p className="error" role="alert">{error}</p>}
  </section>
}
