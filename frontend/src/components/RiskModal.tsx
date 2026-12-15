import { useEffect, useState } from 'react'
import { CaravanRequest, deleteRisk, getRisk, RiskAssessment } from '../api'

interface Props {
  request: CaravanRequest
  mayEdit: boolean
  onClose: () => void
  onUpdated: (request: CaravanRequest) => void
}

function cargoTier(caps: number): string {
  if (caps >= 20000) return '≥ 20 000 → +30'
  if (caps >= 5000) return '5 000–19 999 → +20'
  if (caps >= 1000) return '1 000–4 999 → +10'
  return '< 1 000 → +0'
}

function statusNote(status: string): string {
  if (status === 'STALE') return 'Данные Wasteland Intel старше 24 ч — оценка приблизительная.'
  if (status === 'NA') return 'Wasteland Intel недоступен — risk_score не рассчитан.'
  return 'Данные актуальны.'
}

export default function RiskModal({ request, mayEdit, onClose, onUpdated }: Props) {
  const [risk, setRisk] = useState<RiskAssessment | null>(null)
  const [loading, setLoading] = useState(true)
  const [deleting, setDeleting] = useState(false)

  useEffect(() => {
    getRisk(request.id, request.organizationId)
      .then(setRisk)
      .catch(() => setRisk(null))
      .finally(() => setLoading(false))
  }, [request.id, request.organizationId])

  async function onDelete() {
    setDeleting(true)
    try {
      const updated = await deleteRisk(request.id, request.organizationId)
      onUpdated(updated)
      onClose()
    } finally {
      setDeleting(false)
    }
  }

  return (
    <div className="modal-overlay" data-testid="risk-modal-overlay" onClick={onClose}>
      <div className="modal" role="dialog" aria-modal="true" aria-label="Как получен risk_score" data-testid="risk-modal" onClick={(e) => e.stopPropagation()}>
        <div className="modal-head">
          <h3>Как получен risk_score</h3>
          <button className="link" aria-label="Закрыть" data-testid="risk-modal-close" onClick={onClose}>✕</button>
        </div>
        <div className="muted small" data-testid="risk-modal-route">
          {request.origin} → {request.destination} · {request.routeName}
        </div>

        {loading ? (
          <div className="muted" data-testid="risk-modal-loading">Загрузка...</div>
        ) : !risk ? (
          <div className="muted" data-testid="risk-modal-empty">Оценка ещё не рассчитана.</div>
        ) : (
          <>
            <div className="muted small modal-asof" data-testid="risk-modal-as-of">
              Источник: Wasteland Intel, данные на {risk.asOf ?? '—'}
            </div>

            <table className="inner" data-testid="risk-modal-segments">
              <thead>
                <tr>
                  <th>Участок</th>
                  <th>Угроза</th>
                  <th>Уровень</th>
                </tr>
              </thead>
              <tbody>
                {risk.segments.map((s, i) => (
                  <tr key={s.segment} data-testid={`risk-modal-segment-${i}`}>
                    <td>{s.segment}</td>
                    <td data-testid={`risk-modal-segment-${i}-threats`}>{s.threats.join(', ') || '—'}</td>
                    <td data-testid={`risk-modal-segment-${i}-level`}>{s.threatLevel}</td>
                  </tr>
                ))}
              </tbody>
            </table>

            <div className="derivation">
              <div className="step">
                <span>Сумма уровней угроз</span>
                <b data-testid="risk-modal-threat-sum">{risk.threatSum}</b>
              </div>
              <div className="step">
                <span>База = сумма × 6 (макс. 100)</span>
                <b data-testid="risk-modal-base">{risk.base}</b>
              </div>
              <div className="step">
                <span>Ценность груза {request.cargoValueCaps} крышек ({cargoTier(request.cargoValueCaps)})</span>
                <b data-testid="risk-modal-cargo-factor">+{risk.cargoFactor}</b>
              </div>
              <div className="step total">
                <span>Итог = min(100, база + коэф. груза)</span>
                <b data-testid="risk-modal-score">{risk.score ?? '—'}</b>
              </div>
            </div>

            <div className="rec modal-rec" data-testid="risk-modal-recommendation">{risk.recommendation}</div>
            <div className="muted small" data-testid="risk-modal-status-note">{statusNote(risk.status)}</div>

            {mayEdit && <div className="modal-actions">
              <button className="danger" data-testid="risk-modal-delete" onClick={onDelete} disabled={deleting}>
                {deleting ? 'Удаление...' : 'Удалить оценку'}
              </button>
              <span className="muted small">
                после удаления нажмите «Пересчитать риск» в реестре — оценка появится заново
              </span>
            </div>}
          </>
        )}
      </div>
    </div>
  )
}
