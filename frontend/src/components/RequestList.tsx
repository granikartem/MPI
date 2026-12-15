import { useEffect, useState } from 'react'
import { CaravanRequest, recalcRisk, RegistryRow } from '../api'
import RiskBadge from './RiskBadge'
import RiskModal from './RiskModal'
import StatusBadge from './StatusBadge'
import StatusModal from './StatusModal'

interface Props {
  organizationId: string
  role: string
  rows: RegistryRow[]
  onChanged: () => void
  onOpenTrip: (id: string) => void
}

function formatEta(hours: number | null): string {
  if (hours === null) return '—'
  const minutes = Math.round(hours * 60)
  const days = Math.floor(minutes / 1440)
  const rest = Math.floor(minutes / 60) % 24
  return [days > 0 && `${days} д`, `${rest} ч`, minutes % 60 > 0 && `${minutes % 60} мин`].filter(Boolean).join(' ')
}

function formatMoment(value: string | null): string {
  if (value === null) return '—'
  const d = new Date(value)
  return Number.isNaN(d.getTime()) ? value : d.toLocaleString('ru-RU')
}

function errorText(e: unknown): string {
  const message = (e as { response?: { data?: { message?: string } } })?.response?.data?.message
  return message ?? 'Не удалось пересчитать risk_score'
}

function actorOf(row: RegistryRow): string {
  const role = row.lastStatusActorRoleLabel
  if (role === null) return '—'
  return row.lastStatusActorName ? `${role} · ${row.lastStatusActorName}` : role
}

function toRequest(row: RegistryRow, organizationId: string): CaravanRequest {
  return {
    id: row.id,
    organizationId,
    origin: row.origin,
    destination: row.destination,
    departureDate: row.departureDate,
    cargoDescription: row.cargoDescription,
    cargoValueCaps: row.cargoValueCaps,
    routeCode: row.routeCode,
    routeName: row.routeName,
    etaHours: row.etaHours,
    riskScore: row.riskScore,
    riskStatus: row.riskStatus,
    recommendation: row.recommendation,
    status: row.status,
    statusLabel: row.statusLabel,
    createdAt: row.createdAt,
  }
}

export default function RequestList({ organizationId, role, rows, onChanged, onOpenTrip }: Props) {
  const [riskFor, setRiskFor] = useState<CaravanRequest | null>(null)
  const [statusFor, setStatusFor] = useState<CaravanRequest | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => setError(null), [rows])

  async function recalc(id: string) {
    setBusy(id)
    setError(null)
    try {
      await recalcRisk(id, organizationId)
      onChanged()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(null)
    }
  }

  return (
    <>
      {error && (
        <div className="card">
          <div className="error" role="alert" data-testid="registry-list-error">{error}</div>
        </div>
      )}

      {rows.length > 0 && (
        <div className="card">
          <div className="registry-table">
            <table data-testid="registry-table">
              <thead>
                <tr>
                  <th>Маршрут (id · название)</th>
                  <th>Откуда → Куда</th>
                  <th>Отправка</th>
                  <th>Груз</th>
                  <th>ETA</th>
                  <th>risk_score</th>
                  <th>Статус</th>
                  <th>Внимание</th>
                  <th>Изменение статуса</th>
                  <th></th>
                </tr>
              </thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id} data-testid={`registry-row-${r.id}`} className={r.attention.length > 0 ? 'row-attention' : ''}>
                    <td data-testid={`registry-route-${r.id}`}>
                      {r.routeCode && <span className="route-code">{r.routeCode}</span>}
                      {r.routeName ?? '—'}
                    </td>
                    <td data-testid={`registry-path-${r.id}`}>
                      {r.origin} → {r.destination}
                    </td>
                    <td data-testid={`registry-departure-${r.id}`}>{r.departureDate}</td>
                    <td data-testid={`registry-cargo-${r.id}`}>
                      {r.cargoDescription || '—'}
                      <div className="muted small" data-testid={`registry-cargo-value-${r.id}`}>{r.cargoValueCaps} крышек</div>
                    </td>
                    <td data-testid={`registry-eta-${r.id}`}>{formatEta(r.etaHours)}</td>
                    <td data-testid={`registry-risk-${r.id}`}>
                      <RiskBadge
                        score={r.riskScore}
                        status={r.riskStatus}
                        onClick={() => setRiskFor(toRequest(r, organizationId))}
                        testId={`registry-risk-badge-${r.id}`}
                      />
                      <div className="muted small" data-testid={`registry-risk-level-${r.id}`}>{r.riskLevelLabel}</div>
                      {r.recommendation && <div className="rec" data-testid={`registry-recommendation-${r.id}`}>{r.recommendation}</div>}
                    </td>
                    <td data-testid={`registry-status-${r.id}`}>
                      <StatusBadge
                        status={r.status}
                        label={r.statusLabel}
                        onClick={() => setStatusFor(toRequest(r, organizationId))}
                        testId={`registry-status-badge-${r.id}`}
                      />
                    </td>
                    <td data-testid={`registry-attention-${r.id}`}>
                      {r.attention.length === 0 ? (
                        <span className="muted small">—</span>
                      ) : (
                        <div className="attention-marks">
                          {r.attention.map((a) => (
                            <span key={a.code} className="attention-mark" data-testid={`registry-attention-${r.id}-${a.code}`}>
                              {a.label}
                            </span>
                          ))}
                        </div>
                      )}
                    </td>
                    <td data-testid={`registry-last-change-${r.id}`}>
                      <div className="small">{formatMoment(r.lastStatusChangeAt)}</div>
                      <div className="muted small" data-testid={`registry-last-actor-${r.id}`}>{actorOf(r)}</div>
                      {r.lastStatusReason && <div className="muted small" data-testid={`registry-last-reason-${r.id}`}>{r.lastStatusReason}</div>}
                    </td>
                    <td>
                      <button type="button" className="link" data-testid={`registry-open-${r.id}`} onClick={() => onOpenTrip(r.id)}>Карточка рейса</button>
                      {!r.terminal && (role === 'DISPATCHER' || role === 'SUPERUSER') && (
                      <button
                        className="link"
                        data-testid={`registry-recalc-${r.id}`}
                        disabled={busy === r.id}
                        onClick={() => recalc(r.id)}
                      >
                        {busy === r.id ? '...' : 'Пересчитать риск'}
                      </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {riskFor && (
        <RiskModal
          request={riskFor}
          mayEdit={(role === 'DISPATCHER' || role === 'SUPERUSER') && !['CLOSED', 'CANCELLED'].includes(riskFor.status)}
          onClose={() => setRiskFor(null)}
          onUpdated={() => onChanged()}
        />
      )}

      {statusFor && (
        <StatusModal
          request={statusFor}
          role={role}
          onClose={() => setStatusFor(null)}
          onUpdated={(updated) => {
            setStatusFor(updated)
            onChanged()
          }}
        />
      )}
    </>
  )
}
