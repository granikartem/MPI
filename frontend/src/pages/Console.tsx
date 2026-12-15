import { useCallback, useEffect, useState } from 'react'
import {
  Checkpoint,
  CurrentUser,
  apiError,
  getCheckpoints,
  getHealth,
  getOrganizationStaff,
  getOrganizations,
  getRoutes,
  HealthResponse,
  Organization,
  RouteOption,
  StaffMember,
} from '../api'
import RequestForm from '../components/RequestForm'
import RequestRegistry from '../components/RequestRegistry'
import StaffDirectory from '../components/StaffDirectory'
import TripDetail from '../components/TripDetail'
import UserBar from '../components/UserBar'
import { useDeliveryQueue } from '../deliveryQueue'
import { useFieldQueue } from '../fieldQueue'
import { kindLabels } from '../components/FieldOperations'
import IncidentNotices from '../components/IncidentNotices'
import { navigate, subscribeRouter } from '../router'

function selectedOrgId(): string | null {
  return new URLSearchParams(window.location.search).get('org')
}

export default function Console({ user, onSignedOut }: { user: CurrentUser; onSignedOut: () => void }) {
  const superuser = user.role === 'SUPERUSER'
  const [health, setHealth] = useState<HealthResponse | null>(null)
  const [organizations, setOrganizations] = useState<Organization[]>([])
  const [pickedOrgId, setPickedOrgId] = useState<string | null>(selectedOrgId())

  useEffect(() => {
    getHealth().then(setHealth).catch(() => setHealth(null))
    if (superuser) {
      getOrganizations().then(setOrganizations).catch(() => setOrganizations([]))
    }
    return subscribeRouter(() => setPickedOrgId(selectedOrgId()))
  }, [superuser])

  // FR-24: обычный пользователь работает только в своей организации, выбирать нечего.
  const orgId = superuser ? pickedOrgId : user.organizationId
  const org = organizations.find((o) => o.id === orgId) ?? null

  return (
    <div className="app" data-testid="console-page">
      <header>
        <div className="header-top">
          <h1>CARAVAN // DISPATCH TERMINAL</h1>
          <div className="header-actions">
            {superuser && (
              <button className="link" data-testid="console-nav-organizations" onClick={() => navigate('/organizations')}>консоль организаций</button>
            )}
            {(superuser ? !!orgId : user.role === 'DISPATCHER') && (
              <button className="link" data-testid="console-nav-users" onClick={() => navigate(superuser ? `/users?org=${orgId}` : '/users')}>
                пользователи
              </button>
            )}
            <button className="link" data-testid="console-nav-home" onClick={() => navigate('/')}>← на главную</button>
            <UserBar user={user} onSignedOut={onSignedOut} />
          </div>
        </div>
        <div className="health" data-testid="console-health">
          {health ? (
            <>
              <span className={`dot ${health.status === 'ok' ? 'ok' : 'bad'}`} />
              сервер: {health.status} · PG: {health.postgres} · Mongo: {health.mongo}
            </>
          ) : (
            <>
              <span className="dot bad" /> сервер недоступен
            </>
          )}
        </div>
      </header>

      <main>
        {orgId ? (
          <OrgDispatch key={`${user.userId}:${orgId}`} org={org} orgId={orgId} user={user} />
        ) : superuser ? (
          <OrgPicker organizations={organizations} />
        ) : (
          <div className="card" data-testid="console-no-organization">
            <h2>Организация не назначена</h2>
            <p className="muted small">
              У учётной записи нет организации — обратитесь к администратору (FR-24).
            </p>
          </div>
        )}
      </main>
    </div>
  )
}

function OrgPicker({ organizations }: { organizations: Organization[] }) {
  return (
    <div className="card" data-testid="console-org-picker">
      <h2>Организации</h2>
      <p className="muted small">Выберите организацию, чтобы работать с её рейсами.</p>
      {organizations.length === 0 ? (
        <div className="muted" data-testid="console-org-picker-empty">
          Организаций пока нет. Создайте в{' '}
          <button className="link" data-testid="console-org-picker-create" onClick={() => navigate('/organizations')}>консоли организаций</button>.
        </div>
      ) : (
        <table data-testid="console-org-picker-table">
          <thead>
            <tr>
              <th>Организация</th>
              <th>Подписка</th>
              <th>Пользователи</th>
              <th>Статус</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            {organizations.map((o) => (
              <tr key={o.id} data-testid={`console-org-row-${o.id}`}>
                <td data-testid={`console-org-name-${o.id}`}>{o.name}</td>
                <td data-testid={`console-org-tier-${o.id}`}>{o.subscriptionTier}</td>
                <td data-testid={`console-org-users-${o.id}`}>{o.userCount}</td>
                <td data-testid={`console-org-status-${o.id}`}>{o.status}</td>
                <td>
                  <button data-testid={`console-org-open-${o.id}`} onClick={() => navigate(`/requests?org=${o.id}`)}>Рейсы →</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  )
}

function OrgDispatch({ org, orgId, user }: { org: Organization | null; orgId: string; user: CurrentUser }) {
  const superuser = user.role === 'SUPERUSER'
  const dispatcher = user.role === 'DISPATCHER'
  const [routes, setRoutes] = useState<RouteOption[]>([])
  const [checkpoints, setCheckpoints] = useState<Checkpoint[]>([])
  const [created, setCreated] = useState(0)
  const [detailId, setDetailId] = useState<string | null>(null)
  const [staffOpen, setStaffOpen] = useState(false)
  const [staff, setStaff] = useState<StaffMember[] | null>(null)
  const [staffError, setStaffError] = useState<string | null>(null)
  const changed = useCallback(() => setCreated((n) => n + 1), [])
  const fieldQueue = useFieldQueue(user, changed)
  const queue = useDeliveryQueue(user, changed, fieldQueue.hasPending)

  function loadStaff() {
    setStaffError(null)
    getOrganizationStaff().then(setStaff)
      .catch((e) => setStaffError(apiError(e, 'Не удалось загрузить список сотрудников')))
  }

  useEffect(() => {
    if (dispatcher || superuser) {
      getRoutes().then(setRoutes).catch(() => setRoutes([]))
      getCheckpoints().then(setCheckpoints).catch(() => setCheckpoints([]))
    }
  }, [orgId, dispatcher, superuser])

  return (
    <>
      <div className="card org-banner" data-testid="console-org-banner">
        {superuser && (
          <button className="link" data-testid="console-nav-all-organizations" onClick={() => navigate('/requests')}>← все организации</button>
        )}
        <h2 data-testid="console-org-title">Рейсы · {org?.name ?? 'организация'}</h2>
        {org && <span className="muted small">{org.subscriptionTier} · tenant {org.tenantKey}</span>}
      </div>
      {dispatcher && <section className="card" data-testid="console-staff">
        <button type="button" className="link" data-testid="console-staff-toggle" aria-expanded={staffOpen} onClick={() => {
          if (!staffOpen) loadStaff()
          setStaffOpen(!staffOpen)
        }}>Сотрудники организации</button>
        {staffOpen && (staffError ? <p className="error" role="alert" data-testid="console-staff-error">{staffError} <button type="button" data-testid="console-staff-retry" onClick={loadStaff}>Повторить</button></p>
          : staff ? <StaffDirectory staff={staff} onReload={loadStaff} testIdPrefix="console-staff" /> : <p className="muted small" data-testid="console-staff-loading">Загрузка…</p>)}
      </section>}
      {dispatcher && <IncidentNotices onOpenTrip={setDetailId} />}
      {(dispatcher || superuser) && checkpoints.length > 0 && (
        <RequestForm
          organizationId={orgId}
          routes={routes}
          checkpoints={checkpoints}
          onCreated={(request) => { changed(); setDetailId(request.id) }}
        />
      )}
      {user.role === 'CARAVAN_MASTER' && queue.entries.length > 0 && (
        <div className="card" role="status" data-testid="console-delivery-queue">
          Очередь доставки
          {queue.entries.map((entry) => (
            <button type="button" className="link" key={entry.requestId} data-testid={`console-delivery-queue-item-${entry.requestId}`} onClick={() => setDetailId(entry.requestId)}>
              {entry.data.sealCode} · {entry.error ? 'требует внимания' : 'ожидает отправки'}
            </button>
          ))}
        </div>
      )}
      {fieldQueue.entries.length > 0 && <div className="card" role="status" data-testid="console-field-queue">
        Очередь полевых событий
        {fieldQueue.entries.map((entry) => (
          <button type="button" className="link" key={entry.input.eventId} data-testid={`console-field-queue-item-${entry.input.eventId}`} onClick={() => setDetailId(entry.requestId)}>
            {kindLabels[entry.input.kind]} · {entry.error ? 'требует внимания' : 'ожидает отправки'}
          </button>
        ))}
      </div>}
      <RequestRegistry organizationId={orgId} role={user.role} reloadToken={created} onOpenTrip={setDetailId} />
      {detailId && <TripDetail key={detailId} id={detailId} organizationId={orgId} user={user}
        routes={routes} checkpoints={checkpoints} reloadToken={created} queue={queue} fieldQueue={fieldQueue}
        onClose={() => setDetailId(null)} onChanged={changed} />}
    </>
  )
}
