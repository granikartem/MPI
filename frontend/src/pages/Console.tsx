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
    <div className="app">
      <header>
        <div className="header-top">
          <h1>CARAVAN // DISPATCH TERMINAL</h1>
          <div className="header-actions">
            {superuser && (
              <button className="link" onClick={() => navigate('/organizations')}>консоль организаций</button>
            )}
            {(superuser ? !!orgId : user.role === 'DISPATCHER') && (
              <button className="link" onClick={() => navigate(superuser ? `/users?org=${orgId}` : '/users')}>
                пользователи
              </button>
            )}
            <button className="link" onClick={() => navigate('/')}>← на главную</button>
            <UserBar user={user} onSignedOut={onSignedOut} />
          </div>
        </div>
        <div className="health">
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
          <div className="card">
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
    <div className="card">
      <h2>Организации</h2>
      <p className="muted small">Выберите организацию, чтобы работать с её рейсами.</p>
      {organizations.length === 0 ? (
        <div className="muted">
          Организаций пока нет. Создайте в{' '}
          <button className="link" onClick={() => navigate('/organizations')}>консоли организаций</button>.
        </div>
      ) : (
        <table>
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
              <tr key={o.id}>
                <td>{o.name}</td>
                <td>{o.subscriptionTier}</td>
                <td>{o.userCount}</td>
                <td>{o.status}</td>
                <td>
                  <button onClick={() => navigate(`/requests?org=${o.id}`)}>Рейсы →</button>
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
      <div className="card org-banner">
        {superuser && (
          <button className="link" onClick={() => navigate('/requests')}>← все организации</button>
        )}
        <h2>Рейсы · {org?.name ?? 'организация'}</h2>
        {org && <span className="muted small">{org.subscriptionTier} · tenant {org.tenantKey}</span>}
      </div>
      {dispatcher && <section className="card">
        <button type="button" className="link" aria-expanded={staffOpen} onClick={() => {
          if (!staffOpen) loadStaff()
          setStaffOpen(!staffOpen)
        }}>Сотрудники организации</button>
        {staffOpen && (staffError ? <p className="error" role="alert">{staffError} <button type="button" onClick={loadStaff}>Повторить</button></p>
          : staff ? <StaffDirectory staff={staff} onReload={loadStaff} /> : <p className="muted small">Загрузка…</p>)}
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
        <div className="card" role="status">
          Очередь доставки
          {queue.entries.map((entry) => (
            <button type="button" className="link" key={entry.requestId} onClick={() => setDetailId(entry.requestId)}>
              {entry.data.sealCode} · {entry.error ? 'требует внимания' : 'ожидает отправки'}
            </button>
          ))}
        </div>
      )}
      {fieldQueue.entries.length > 0 && <div className="card" role="status">
        Очередь полевых событий
        {fieldQueue.entries.map((entry) => (
          <button type="button" className="link" key={entry.input.eventId} onClick={() => setDetailId(entry.requestId)}>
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
