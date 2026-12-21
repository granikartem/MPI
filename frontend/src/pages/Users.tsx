import { FormEvent, useCallback, useEffect, useState } from 'react'
import {
  activateUser,
  apiError,
  ASSIGNABLE_ROLES,
  changeUserRole,
  createUser,
  CurrentUser,
  deactivateUser,
  getUsers,
  resetUserCredentials,
  setUserRate,
  UserAccount,
  UserRole,
} from '../api'
import UserBar from '../components/UserBar'
import { navigate } from '../router'

function selectedOrgId(): string | null {
  return new URLSearchParams(window.location.search).get('org')
}

const RATE_MAX = 1_000_000

/** Причина, по которой ставку нельзя сохранить (проверяется до запроса к серверу). */
function rateProblem(value: string): string {
  const text = value.trim()
  if (text === '') return 'Укажите ставку — целое число от 0 до 1 000 000 крышек за сутки'
  const number = Number(text)
  if (!Number.isFinite(number)) return 'Ставка должна быть числом'
  if (!Number.isInteger(number)) return 'Ставка должна быть целым числом крышек за сутки'
  if (number < 0) return 'Ставка не может быть отрицательной'
  if (number > RATE_MAX) return 'Ставка не может превышать 1000000 крышек'
  return ''
}

/** Причина, по которой временный пароль нельзя принять (проверяется до запроса к серверу). */
function resetPasswordProblem(value: string): string {
  if (value === '') return 'Введите временный пароль — не короче 8 символов'
  if (value.length < 8) return 'Временный пароль: не короче 8 символов'
  return ''
}

/** UC-26…UC-31: учётные записи организации. */
export default function Users({ user, onSignedOut }: { user: CurrentUser; onSignedOut: () => void }) {
  const superuser = user.role === 'SUPERUSER'
  // FR-24/FR-25: диспетчер видит только свою организацию, суперпользователь выбирает её в адресе.
  const orgId = superuser ? selectedOrgId() : user.organizationId
  const [users, setUsers] = useState<UserAccount[]>([])
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(false)

  const load = useCallback(() => {
    if (!orgId) return
    setLoading(true)
    setError('')
    getUsers(superuser ? orgId : null)
      .then(setUsers)
      .catch((e) => setError(apiError(e, 'Не удалось загрузить пользователей')))
      .finally(() => setLoading(false))
  }, [orgId, superuser])

  useEffect(load, [load])

  function replace(updated: UserAccount) {
    setUsers((list) => list.map((u) => (u.id === updated.id ? updated : u)))
  }

  const allowed = user.role === 'DISPATCHER' || superuser

  return (
    <div className="app" data-testid="users-page">
      <header>
        <div className="header-top">
          <h1>CARAVAN // USER ACCOUNTS</h1>
          <div className="header-actions">
            {superuser && <button className="link" data-testid="users-nav-organizations" onClick={() => navigate('/organizations')}>консоль организаций</button>}
            <button className="link" data-testid="users-nav-requests" onClick={() => navigate(superuser && orgId ? `/requests?org=${orgId}` : '/requests')}>
              ← к рейсам
            </button>
            <UserBar user={user} onSignedOut={onSignedOut} />
          </div>
        </div>
      </header>
      <main>
        {!allowed ? (
          <div className="card" data-testid="users-forbidden"><h2>Недоступно</h2><p className="muted small">Управлять учётными записями может диспетчер.</p></div>
        ) : !orgId ? (
          <div className="card" data-testid="users-no-organization">
            <h2>Организация не выбрана</h2>
            <p className="muted small">Откройте пользователей из консоли организаций.</p>
          </div>
        ) : (
          <>
            <CreateUserForm orgId={superuser ? orgId : null} onCreated={(created) => setUsers((l) => [...l, created])} />
            <section className="card" data-testid="users-list">
              <h2>Пользователи организации</h2>
              {loading && <p className="muted small" data-testid="users-loading">Загрузка…</p>}
              {error && <p className="error" role="alert" data-testid="users-error">{error}</p>}
              {!loading && users.length === 0 && !error && <p className="muted small" data-testid="users-empty">Пользователей пока нет.</p>}
              {users.length > 0 && (
                <div className="registry-table">
                  <table data-testid="users-table">
                    <thead>
                      <tr><th>ФИО / логин</th><th>Роль</th><th>Ставка, кр./сут.</th><th>Доступ</th><th>Действия</th></tr>
                    </thead>
                    <tbody>
                      {users.map((u) => (
                        <UserRow key={u.id} account={u} self={u.id === user.userId}
                                 orgId={superuser ? orgId : null} onChanged={replace} />
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </section>
          </>
        )}
      </main>
    </div>
  )
}

/** UC-26: создание учётной записи. */
function CreateUserForm({ orgId, onCreated }: { orgId: string | null; onCreated: (u: UserAccount) => void }) {
  const [fullName, setFullName] = useState('')
  const [role, setRole] = useState<UserRole>('CARAVAN_MASTER')
  const [login, setLogin] = useState('')
  const [password, setPassword] = useState('')
  const [contact, setContact] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [done, setDone] = useState('')

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError('')
    setDone('')
    try {
      const created = await createUser(
        { fullName, role, login, initialPassword: password, contactChannel: contact }, orgId)
      onCreated(created)
      setDone(`Создана учётная запись ${created.login} · ${created.roleLabel}`)
      setFullName(''); setLogin(''); setPassword(''); setContact('')
    } catch (err) {
      setError(apiError(err, 'Не удалось создать учётную запись'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="card" data-testid="users-form" onSubmit={submit}>
      <h2>Новая учётная запись</h2>
      <label>ФИО<input data-testid="users-form-full-name" placeholder="Например, Иван Петров" value={fullName} onChange={(e) => setFullName(e.target.value)} required /></label>
      <label>Роль
        <select data-testid="users-form-role" value={role} onChange={(e) => setRole(e.target.value as UserRole)}>
          {ASSIGNABLE_ROLES.map((r) => <option key={r.id} value={r.id}>{r.label}</option>)}
        </select>
      </label>
      <label>Логин<input data-testid="users-form-login" placeholder="Например, i.petrov" value={login} onChange={(e) => setLogin(e.target.value)} required autoComplete="off" /></label>
      <label>Начальный пароль
        <input type="password" data-testid="users-form-password" placeholder="Не короче 8 символов" value={password} onChange={(e) => setPassword(e.target.value)}
               required minLength={8} autoComplete="new-password" />
      </label>
      <label>Канал связи<input data-testid="users-form-contact" value={contact} onChange={(e) => setContact(e.target.value)} /></label>
      <p className="muted small" data-testid="users-form-hint">Пароль не короче 8 символов; при первом входе пользователь сам задаст новый.</p>
      {error && <p className="error" role="alert" data-testid="users-form-error">{error}</p>}
      {done && <p role="status" data-testid="users-form-success">{done}</p>}
      <button type="submit" data-testid="users-form-submit" disabled={busy}>{busy ? 'Создаём…' : 'Создать'}</button>
    </form>
  )
}

type Pending = null | 'deactivate' | 'role' | 'reset'

function UserRow({ account, self, orgId, onChanged }: {
  account: UserAccount; self: boolean; orgId: string | null; onChanged: (u: UserAccount) => void
}) {
  const [role, setRole] = useState<UserRole>(account.role)
  const [rate, setRate] = useState(account.rateCaps == null ? '' : String(account.rateCaps))
  const [rateTouched, setRateTouched] = useState(false)
  const [pending, setPending] = useState<Pending>(null)
  const [resetPassword, setResetPassword] = useState('')
  const [resetLogin, setResetLogin] = useState('')
  const [resetTouched, setResetTouched] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const tid = (name: string) => `users-row-${account.id}-${name}`

  // UI-79: недопустимый ввод в строке объясняется у поля, а не молчаливым disabled.
  const rateIssue = rateTouched ? rateProblem(rate) : ''
  const resetIssue = pending === 'reset' && resetTouched ? resetPasswordProblem(resetPassword) : ''
  const message = error || rateIssue || resetIssue

  async function run(action: () => Promise<UserAccount>) {
    setBusy(true)
    setError('')
    try {
      const updated = await action()
      onChanged(updated)
      setRole(updated.role)
      setRate(updated.rateCaps == null ? '' : String(updated.rateCaps))
      setPending(null)
      setResetPassword('')
      setResetLogin('')
      setRateTouched(false)
      setResetTouched(false)
    } catch (err) {
      setError(apiError(err, 'Операция не выполнена'))
    } finally {
      setBusy(false)
    }
  }

  function saveRate() {
    const issue = rateProblem(rate)
    setRateTouched(true)
    if (issue) {
      setError(issue)
      return
    }
    void run(() => setUserRate(account.id, Number(rate), orgId))
  }

  function cancelPending() {
    if (pending === 'role') setRole(account.role)
    setPending(null)
    setError('')
    setResetTouched(false)
  }

  return (
    <>
      <tr data-testid={`users-row-${account.id}`}>
        <td data-testid={tid('name')}>{account.fullName}{self && ' (вы)'}<br /><span className="muted small" data-testid={tid('login')}>{account.login}</span></td>
        <td>
          <select data-testid={tid('role')} value={role} aria-label={`Роль ${account.login}`} onChange={(e) => {
            setRole(e.target.value as UserRole)
            setPending(e.target.value === account.role ? null : 'role')
            setError('')
          }}>
            {ASSIGNABLE_ROLES.map((r) => <option key={r.id} value={r.id}>{r.label}</option>)}
          </select>
        </td>
        <td>
          <input type="number" data-testid={tid('rate')} min={0} max={RATE_MAX} step={1} value={rate} style={{ width: '6rem' }}
                 aria-label={`Ставка ${account.login}`}
                 onFocus={(e) => { e.currentTarget.select(); setRateTouched(true) }}
                 onChange={(e) => { setRate(e.target.value); setRateTouched(true); setError('') }} />
          <button type="button" data-testid={tid('rate-save')}
                  disabled={busy || rate === '' || (rateProblem(rate) === '' && Number(rate) === account.rateCaps)}
                  onClick={saveRate}>Сохранить</button>
        </td>
        <td data-testid={tid('access')}>
          {account.active ? 'Активна' : 'Деактивирована'}
          {account.mustChangePassword && <><br /><span className="muted small" data-testid={tid('must-change-password')}>ждёт смены пароля</span></>}
        </td>
        <td>
          {account.active
            ? <button type="button" data-testid={tid('deactivate')} disabled={busy} onClick={() => { setPending('deactivate'); setError('') }}>Деактивировать</button>
            : <button type="button" data-testid={tid('activate')} disabled={busy} onClick={() => run(() => activateUser(account.id, orgId))}>Восстановить</button>}
          <button type="button" data-testid={tid('reset')} disabled={busy} onClick={() => {
            setPending(pending === 'reset' ? null : 'reset')
            setResetTouched(false)
            setResetPassword('')
            setResetLogin('')
            setError('')
          }}>
            Сбросить пароль
          </button>
        </td>
      </tr>
      {(pending || message) && (
        <tr data-testid={tid('confirm')}>
          <td colSpan={5}>
            {pending === 'role' && <>
              Сменить роль «{account.roleLabel}» на «{ASSIGNABLE_ROLES.find((r) => r.id === role)?.label}»?{' '}
              <button type="button" data-testid={tid('role-confirm')} disabled={busy} onClick={() => run(() => changeUserRole(account.id, role, orgId))}>Подтвердить</button>
              <button type="button" data-testid={tid('role-cancel')} onClick={cancelPending}>Отмена</button>
            </>}
            {pending === 'deactivate' && <>
              Деактивировать {account.login}? Доступ прекратится сразу, история действий сохранится.{' '}
              <button type="button" data-testid={tid('deactivate-confirm')} disabled={busy} onClick={() => run(() => deactivateUser(account.id, orgId))}>Подтвердить</button>
              <button type="button" data-testid={tid('deactivate-cancel')} onClick={cancelPending}>Отмена</button>
            </>}
            {pending === 'reset' && <>
              <input data-testid={tid('reset-login')} aria-label="Новый логин (необязательно)" placeholder="Новый логин (необязательно)" value={resetLogin}
                     onChange={(e) => { setResetLogin(e.target.value); setError('') }} autoComplete="off" />
              <input type="password" data-testid={tid('reset-password')} aria-label="Временный пароль" placeholder="Временный пароль, от 8 символов" value={resetPassword}
                     onChange={(e) => { setResetPassword(e.target.value); setResetTouched(true); setError('') }} autoComplete="new-password" />
              <button type="button" data-testid={tid('reset-confirm')} disabled={busy || resetPassword.length < 8}
                      onClick={() => run(() => resetUserCredentials(account.id,
                        { newLogin: resetLogin || undefined, newPassword: resetPassword }, orgId))}>
                Сбросить
              </button>
              <button type="button" data-testid={tid('reset-cancel')} onClick={cancelPending}>Отмена</button>
            </>}
            {message && <p className="error" role="alert" data-testid={tid('error')}>{message}</p>}
          </td>
        </tr>
      )}
    </>
  )
}
