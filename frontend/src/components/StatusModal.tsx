import { useCallback, useEffect, useState } from 'react'
import {
  CaravanRequest,
  changeStatus,
  getStatusHistory,
  getStatusInfo,
  RequestStatusInfo,
  StatusHistoryEntry,
  StatusTransition,
} from '../api'
import StatusBadge from './StatusBadge'

interface Props {
  request: CaravanRequest
  role: string
  onClose: () => void
  onUpdated: (request: CaravanRequest) => void
}

const ROLES = [
  { value: 'DISPATCHER', label: 'Диспетчер караванов' },
  { value: 'CARAVAN_MASTER', label: 'Караван-мастер' },
]

function formatMoment(value: string): string {
  const d = new Date(value)
  return Number.isNaN(d.getTime()) ? value : d.toLocaleString('ru-RU')
}

function errorText(e: unknown): string {
  const message = (e as { response?: { data?: { message?: string } } })?.response?.data?.message
  return message ?? 'Не удалось выполнить переход статуса'
}

export default function StatusModal({ request, role, onClose, onUpdated }: Props) {
  const [info, setInfo] = useState<RequestStatusInfo | null>(null)
  const [history, setHistory] = useState<StatusHistoryEntry[]>([])
  const [reason, setReason] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState<string | null>(null)

  const reload = useCallback(() => {
    getStatusInfo(request.id, request.organizationId).then(setInfo).catch((e) => setError(errorText(e)))
    getStatusHistory(request.id, request.organizationId).then(setHistory).catch((e) => setError(errorText(e)))
  }, [request.id, request.organizationId])

  useEffect(reload, [reload])

  function blockerFor(t: StatusTransition): string | null {
    if (t.blockedReason) return t.blockedReason
    if (!t.roles.includes(role)) {
      const allowed = t.roles.map((r) => ROLES.find((x) => x.value === r)?.label ?? r).join(', ')
      return `Действие доступно роли: ${allowed}`
    }
    if (t.reasonRequired && reason.trim() === '') return 'Укажите причину перехода'
    return null
  }

  async function apply(t: StatusTransition) {
    setError(null)
    setBusy(t.to)
    try {
      const updated = await changeStatus(request.id, {
        targetStatus: t.to,
        reason: reason.trim() || undefined,
      })
      onUpdated(updated)
      setReason('')
      reload()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(null)
    }
  }

  return (
    <div className="modal-overlay" data-testid="status-modal-overlay" onClick={onClose}>
      <div className="modal" role="dialog" aria-modal="true" aria-label="Статус рейса" data-testid="status-modal" onClick={(e) => e.stopPropagation()}>
        <div className="modal-head">
          <h3>Статус рейса</h3>
          <button className="link" aria-label="Закрыть" data-testid="status-modal-close" onClick={onClose}>✕</button>
        </div>
        <div className="muted small" data-testid="status-modal-route">
          {request.origin} → {request.destination} · {request.routeName ?? 'маршрут не задан'}
        </div>

        <div className="status-current">
          <span className="muted small">Текущий статус:</span>
          <StatusBadge status={info?.status ?? request.status} label={info?.statusLabel} testId="status-modal-current" />
        </div>

        {error && <div className="error" role="alert" data-testid="status-modal-error">{error}</div>}

        {info?.terminal ? (
          <div className="muted small" data-testid="status-modal-terminal">
            Статус финальный — дальнейшие переходы статусной моделью не предусмотрены.
          </div>
        ) : (
          <>
            <label>
              Причина перехода
              <textarea
                data-testid="status-modal-reason"
                value={reason}
                onChange={(e) => setReason(e.target.value)}
                placeholder="Обязательна при фиксации задержки"
              />
            </label>

            <div className="transitions" data-testid="status-modal-transitions">
              {(info?.transitions ?? []).map((t) => {
                const blocked = blockerFor(t)
                return (
                  <div className="transition" key={t.to} data-testid={`status-modal-transition-${t.to}`}>
                    <div className="transition-head">
                      <button
                        data-testid={`status-modal-apply-${t.to}`}
                        disabled={blocked !== null || busy !== null}
                        title={blocked ?? ''}
                        onClick={() => apply(t)}
                      >
                        {busy === t.to ? '...' : t.action}
                      </button>
                      <StatusBadge status={t.to} label={`→ ${t.toLabel}`} testId={`status-modal-target-${t.to}`} />
                    </div>
                    {blocked && <div className="muted small" data-testid={`status-modal-blocked-${t.to}`}>{blocked}</div>}
                  </div>
                )
              })}
            </div>
          </>
        )}

        <div className="derivation">
          <div className="muted small">История изменений статуса (FR-3)</div>
          <table className="inner" data-testid="status-modal-history">
            <thead>
              <tr>
                <th>Когда</th>
                <th>Переход</th>
                <th>Кто</th>
                <th>Причина</th>
              </tr>
            </thead>
            <tbody>
              {history.map((h) => (
                <tr key={h.id} data-testid={`status-modal-history-row-${h.id}`}>
                  <td className="small">{formatMoment(h.occurredAt)}</td>
                  <td className="small">
                    {h.fromLabel ? `${h.fromLabel} → ` : ''}
                    <b>{h.toLabel}</b>
                  </td>
                  <td className="small">
                    {h.actorRoleLabel}
                    {h.actorName ? ` · ${h.actorName}` : ''}
                  </td>
                  <td className="small">{h.reason ?? '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  )
}
