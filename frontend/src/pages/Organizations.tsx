import { Fragment, useEffect, useMemo, useRef, useState } from 'react'
import {
  apiError,
  createOrganization,
  CurrentUser,
  getHealth,
  getOrganizations,
  HealthResponse,
  Organization,
} from '../api'
import OrganizationAdmin from '../components/OrganizationAdmin'
import UserBar from '../components/UserBar'
import { navigate } from '../router'

const TIERS = [
  {
    id: 'BASIC',
    name: 'BASIC',
    price: '200 caps / мес.',
    features: ['до 3 диспетчеров', 'до 50 рейсов / мес', 'Intel: базовый'],
  },
  {
    id: 'STANDARD',
    name: 'STANDARD',
    price: '600 caps / мес.',
    features: ['до 10 диспетчеров', 'до 300 рейсов / мес', 'Intel: расширенный'],
  },
  {
    id: 'PRO',
    name: 'PRO',
    price: '1 500 caps / мес.',
    features: ['без лимита', 'SLA 99.5%', 'Intel: live-feed + API'],
  },
]

function tierPrice(tier: string) {
  return TIERS.find((t) => t.id === tier)?.price ?? '—'
}

export default function Organizations({ user, onSignedOut }: { user: CurrentUser; onSignedOut: () => void }) {
  const [health, setHealth] = useState<HealthResponse | null>(null)
  const [organizations, setOrganizations] = useState<Organization[]>([])
  // Если браузер уже знает, что связи нет, ошибку загрузки показываем сразу, не «пустой» реестр.
  const [organizationsError, setOrganizationsError] = useState<string | null>(() =>
    typeof navigator !== 'undefined' && navigator.onLine === false
      ? 'Нет связи с сервером — не удалось загрузить организации'
      : null)
  const [organizationsLoading, setOrganizationsLoading] = useState(true)
  // Номер актуального запроса списка: ответы устаревших GET (StrictMode шлёт два) не должны
  // перезаписывать список после только что созданной организации.
  const loadSeq = useRef(0)
  const [navHint, setNavHint] = useState<string | null>(null)
  const [name, setName] = useState('Crimson Caravan Company')
  const [subscriptionTier, setSubscriptionTier] = useState('STANDARD')
  const [legalAddress, setLegalAddress] = useState('Freeside, North Gate, Block 4, Unit 7 / NCR-registered / New Vegas')
  const [primaryContact, setPrimaryContact] = useState('Alice Hawthorne')
  const [contactChannel, setContactChannel] = useState('a.hawthorne@crimson.cvn')
  const [region, setRegion] = useState('Mojave · NV')
  const [skipDispatcher, setSkipDispatcher] = useState(false)
  const [dispatcherName, setDispatcherName] = useState('Alice Hawthorne')
  const [dispatcherLogin, setDispatcherLogin] = useState('disp.hawthorne')
  const [dispatcherPassword, setDispatcherPassword] = useState('change-me-2281')
  const [dispatcherContact, setDispatcherContact] = useState('disp.hawthorne@crimson.cvn')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [created, setCreated] = useState<Organization | null>(null)

  function loadOrganizations() {
    const seq = ++loadSeq.current
    setOrganizationsLoading(true)
    getOrganizations()
      .then((list) => {
        if (seq !== loadSeq.current) return
        setOrganizations(list); setOrganizationsError(null)
      })
      .catch((e) => {
        if (seq !== loadSeq.current) return
        // UI-33: без связи показываем ошибку загрузки, а не «организаций пока нет».
        setOrganizations([])
        setOrganizationsError(apiError(e, 'Не удалось загрузить организации — сервер недоступен'))
      })
      .finally(() => { if (seq === loadSeq.current) setOrganizationsLoading(false) })
  }

  useEffect(() => {
    getHealth().then(setHealth).catch(() => setHealth(null))
    loadOrganizations()
  }, [])

  const activeUsers = useMemo(
    () => organizations.reduce((sum, org) => sum + org.userCount, 0),
    [organizations],
  )

  async function submit(e: React.FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    setCreated(null)
    try {
      const organization = await createOrganization({
        name,
        subscriptionTier,
        legalAddress,
        primaryContact,
        contactChannel,
        region,
        firstDispatcher: skipDispatcher
          ? undefined
          : {
              fullName: dispatcherName,
              login: dispatcherLogin,
              initialPassword: dispatcherPassword,
              contactChannel: dispatcherContact,
            },
      })
      // Гонка при большом реестре: GET списка, начатый до POST, мог завершиться после него и
      // перезаписать состояние списком без новой организации. Инвалидируем такие ответы.
      loadSeq.current += 1
      setOrganizationsLoading(false)
      setOrganizationsError(null)
      setOrganizations((prev) => [organization, ...prev])
      setCreated(organization)
    } catch (err: any) {
      setError(err?.response?.data?.message ?? 'Ошибка создания организации')
    } finally {
      setBusy(false)
    }
  }

  const [managedId, setManagedId] = useState<string | null>(null)
  const conflict = error?.toLowerCase().includes('существ')

  function reload() {
    getOrganizations()
      .then((list) => { setOrganizations(list); setOrganizationsError(null) })
      .catch(() => undefined)
  }

  return (
    <div className="admin-console" data-testid="organizations-page">
      <header className="admin-header">
        <div>
          <h1>ROBCO PLATFORM // SUPERUSER CONSOLE</h1>
          <div className="admin-sub">PLATFORM v4.21.07 · TENANT OPS</div>
        </div>
        <div className="admin-mode">SUPERUSER MODE</div>
        <div className="admin-user">
          ROLE :: PLATFORM OPERATOR
          <br />
          <UserBar user={user} onSignedOut={onSignedOut} />
          <br />
          <span data-testid="organizations-health">{health ? `API ${health.status} · PG ${health.postgres} · Mongo ${health.mongo}` : 'API недоступен'}</span>
        </div>
      </header>

      <div className="admin-grid">
        <aside className="admin-nav">
          <div className="nav-title">-- PLATFORM --</div>
          <button className="nav-item active" data-testid="organizations-nav-organizations">[&gt;] ORGANIZATIONS</button>
          <button className="nav-item" data-testid="organizations-nav-subscriptions" onClick={() => {
            setNavHint('Подписки организаций — в колонке «Подписка» реестра ниже.')
            document.querySelector('[data-testid="organizations-registry"]')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
          }}>[ ] SUBSCRIPTIONS</button>
          <button className="nav-item" data-testid="organizations-nav-audit" disabled
            title="Экран журнала аудита не реализован — события аудита хранятся в БД">[ ] AUDIT LOG</button>
          <button className="nav-item" data-testid="organizations-nav-dispatch" onClick={() => navigate('/requests')}>[ ] DISPATCH</button>
          {navHint && <div className="muted small" role="status" data-testid="organizations-nav-hint">{navHint}</div>}
          <div className="nav-foot" data-testid="organizations-nav-stats">
            TENANTS: {organizations.length}
            <br />
            ACTIVE USERS: {activeUsers}
            <br />
            STATUS: {health?.status ?? 'offline'}
          </div>
        </aside>

        <main className="admin-main">
          <form className="admin-panel" data-testid="organizations-form" onSubmit={submit}>
            <div className="admin-panel-title">
              <span>CREATE ORGANIZATION</span>
              <span>WIZARD · STEP 1 / 2</span>
            </div>

            <div className="admin-info">
              Tenant-scope создаётся в PostgreSQL, пользователи привязываются к `organization_id`, событие создания
              фиксируется в Audit Log.
            </div>

            <div className="admin-stepper">
              <div className="admin-step active">1 · ДАННЫЕ ОРГАНИЗАЦИИ</div>
              <div className={`admin-step ${skipDispatcher ? '' : 'active'}`}>2 · ПЕРВЫЙ ДИСПЕТЧЕР</div>
            </div>

            {error && (
              <div className="admin-error" role="alert" data-testid="organizations-form-error">
                ✕ {error}
                {conflict && <span> · выберите другое имя или логин</span>}
              </div>
            )}
            {created && (
              <div className="admin-success" role="status" data-testid="organizations-form-success">
                ◆ Организация {created.name} создана · tenant {created.tenantKey}
              </div>
            )}

            <section className="admin-block">
              <h2>STEP 1 · ДАННЫЕ ОРГАНИЗАЦИИ</h2>
              <label className="full">
                NAME · НАЗВАНИЕ ОРГАНИЗАЦИИ
                <input
                  data-testid="organizations-form-name"
                  className={conflict ? 'input-error' : ''}
                  value={name}
                  onFocus={(e) => e.currentTarget.select()}
                  onChange={(e) => setName(e.target.value)}
                  required
                />
              </label>

              <div className="full">
                <div className="field-title">SUBSCRIPTION TIER · УРОВЕНЬ ПОДПИСКИ</div>
                <div className="tier-grid" data-testid="organizations-form-tiers">
                  {TIERS.map((tier) => (
                    <button
                      type="button"
                      key={tier.id}
                      data-testid={`organizations-form-tier-${tier.id}`}
                      aria-pressed={subscriptionTier === tier.id}
                      className={`tier-card ${subscriptionTier === tier.id ? 'selected' : ''}`}
                      onClick={() => setSubscriptionTier(tier.id)}
                    >
                      <b>{tier.name}</b>
                      <span>{tier.price}</span>
                      {tier.features.map((feature) => (
                        <small key={feature}>· {feature}</small>
                      ))}
                    </button>
                  ))}
                </div>
              </div>

              <label className="full">
                LEGAL ADDRESS · ЮРИДИЧЕСКИЙ АДРЕС
                <textarea data-testid="organizations-form-legal-address" value={legalAddress} onChange={(e) => setLegalAddress(e.target.value)} />
              </label>
              <label>
                PRIMARY CONTACT · ОСНОВНОЙ КОНТАКТ
                <input data-testid="organizations-form-primary-contact" value={primaryContact} onChange={(e) => setPrimaryContact(e.target.value)} />
              </label>
              <label>
                HOLOPHONE / EMAIL
                <input data-testid="organizations-form-contact-channel" value={contactChannel} onChange={(e) => setContactChannel(e.target.value)} />
              </label>
              <label>
                REGION
                <input data-testid="organizations-form-region" value={region} onChange={(e) => setRegion(e.target.value)} />
              </label>
            </section>

            <section className={`admin-block ${skipDispatcher ? 'muted-block' : ''}`}>
              <h2>STEP 2 · ПЕРВЫЙ ДИСПЕТЧЕР</h2>
              <label className="check-row full">
                <input
                  type="checkbox"
                  data-testid="organizations-form-skip-dispatcher"
                  checked={skipDispatcher}
                  onChange={(e) => setSkipDispatcher(e.target.checked)}
                />
                SKIP · Пропустить назначение диспетчера
              </label>
              <label>
                FULL NAME · ФИО
                <input
                  data-testid="organizations-form-dispatcher-name"
                  value={dispatcherName}
                  onFocus={(e) => e.currentTarget.select()}
                  onChange={(e) => setDispatcherName(e.target.value)}
                  disabled={skipDispatcher}
                  required={!skipDispatcher}
                />
              </label>
              <label>
                LOGIN · ЛОГИН
                <input
                  data-testid="organizations-form-dispatcher-login"
                  value={dispatcherLogin}
                  onFocus={(e) => e.currentTarget.select()}
                  onChange={(e) => setDispatcherLogin(e.target.value)}
                  disabled={skipDispatcher}
                  required={!skipDispatcher}
                />
              </label>
              <label>
                INITIAL PASSWORD
                <input
                  data-testid="organizations-form-dispatcher-password"
                  value={dispatcherPassword}
                  onFocus={(e) => e.currentTarget.select()}
                  onChange={(e) => setDispatcherPassword(e.target.value)}
                  disabled={skipDispatcher}
                  required={!skipDispatcher}
                />
              </label>
              <label>
                EMAIL / HOLOPHONE
                <input
                  data-testid="organizations-form-dispatcher-contact"
                  value={dispatcherContact}
                  onChange={(e) => setDispatcherContact(e.target.value)}
                  disabled={skipDispatcher}
                />
              </label>
            </section>

            <div className="admin-actions">
              <button type="button" data-testid="organizations-form-back" onClick={() => navigate('/')}>BACK</button>
              <button className="create-button" type="submit" data-testid="organizations-form-submit" disabled={busy}>
                {busy ? 'PROVISIONING...' : 'CREATE ORGANIZATION'}
              </button>
            </div>
          </form>

          <section className="admin-panel org-list" data-testid="organizations-registry">
            <div className="admin-panel-title">
              <span>ORGANIZATION REGISTRY</span>
              <span data-testid="organizations-registry-count">{organizations.length} TENANTS</span>
            </div>
            {organizationsError ? (
              <div className="registry-state" data-testid="organizations-registry-error">
                <div className="error" role="alert" data-testid="organizations-error">{organizationsError}</div>
                <div className="muted small">Реестр организаций не загружен — повторите попытку.</div>
                <button type="button" data-testid="organizations-retry" onClick={loadOrganizations}>Повторить</button>
              </div>
            ) : organizationsLoading ? (
              <div className="muted" data-testid="organizations-registry-loading">Загрузка организаций...</div>
            ) : organizations.length === 0 ? (
              <div className="muted" data-testid="organizations-registry-empty">Организаций пока нет.</div>
            ) : (
              <table data-testid="organizations-registry-table">
                <thead>
                  <tr>
                    <th>Tenant</th>
                    <th>Название</th>
                    <th>Подписка</th>
                    <th>Контакт</th>
                    <th>Пользователи</th>
                    <th>Статус</th>
                    <th>Подписка</th>
                    <th></th>
                  </tr>
                </thead>
                <tbody>
                  {organizations.map((org) => (
                    <Fragment key={org.id}>
                      <tr data-testid={`organizations-row-${org.id}`}>
                        <td data-testid={`organizations-row-${org.id}-tenant`}>{org.tenantKey}</td>
                        <td data-testid={`organizations-row-${org.id}-name`}>{org.name}</td>
                        <td data-testid={`organizations-row-${org.id}-tier`}>{org.subscriptionTier}</td>
                        <td data-testid={`organizations-row-${org.id}-contact`}>{org.primaryContact ?? org.contactChannel ?? '—'}</td>
                        <td data-testid={`organizations-row-${org.id}-users`}>{org.userCount}</td>
                        <td data-testid={`organizations-row-${org.id}-status`}>{org.status}</td>
                        <td data-testid={`organizations-row-${org.id}-subscription`}>
                          {org.subscriptionStatusLabel}
                          {org.subscriptionPeriodEnd ? ` · до ${org.subscriptionPeriodEnd}` : ''}
                        </td>
                        <td>
                          <button type="button" data-testid={`organizations-row-${org.id}-manage`} aria-expanded={managedId === org.id} onClick={() => setManagedId(managedId === org.id ? null : org.id)}>
                            {managedId === org.id ? 'Скрыть' : 'Управление'}
                          </button>
                        </td>
                      </tr>
                      {managedId === org.id && (
                        <tr data-testid={`organizations-row-${org.id}-admin`}>
                          <td colSpan={8}><OrganizationAdmin org={org} onChanged={reload} /></td>
                        </tr>
                      )}
                    </Fragment>
                  ))}
                </tbody>
              </table>
            )}
          </section>
        </main>

        <aside className="admin-summary" data-testid="organizations-summary">
          <h2>SUMMARY</h2>
          <div className="sum-sec">
            <div className="sum-head">-- ORGANIZATION --</div>
            <div className="sum-row"><span>Name:</span><b>{name || '—'}</b></div>
            <div className="sum-row"><span>Tier:</span><b>{subscriptionTier}</b></div>
            <div className="sum-row"><span>Billing:</span><b>{tierPrice(subscriptionTier)}</b></div>
            <div className="sum-row"><span>Region:</span><b>{region || '—'}</b></div>
          </div>
          <div className="sum-sec">
            <div className="sum-head">-- FIRST DISPATCHER --</div>
            <div className="sum-row"><span>Status:</span><b>{skipDispatcher ? 'SKIPPED' : 'READY'}</b></div>
            <div className="sum-row"><span>Login:</span><b>{skipDispatcher ? '—' : dispatcherLogin || '—'}</b></div>
            <div className="sum-row"><span>Access:</span><b>{skipDispatcher ? '—' : 'DISPATCHER'}</b></div>
          </div>
          <div className="sum-effect">
            <b>БУДЕТ СОЗДАНО</b>
            <span>+ TENANT scope</span>
            <span>+ ORG catalog row</span>
            <span>+ USER account {skipDispatcher ? '(later)' : ''}</span>
            <span>+ AUDIT event</span>
          </div>
        </aside>
      </div>
    </div>
  )
}
