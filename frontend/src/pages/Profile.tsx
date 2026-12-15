import { FormEvent, useState } from 'react'
import { apiError, CurrentUser, getMe, updateOwnCredentials } from '../api'
import UserBar from '../components/UserBar'
import { navigate } from '../router'

/** UC-29: свои логин и пароль. Роль и организация здесь не меняются. */
export default function Profile({ user, onSignedOut, onUpdated }: {
  user: CurrentUser; onSignedOut: () => void; onUpdated: (u: CurrentUser) => void
}) {
  const [currentPassword, setCurrentPassword] = useState('')
  const [newLogin, setNewLogin] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [repeat, setRepeat] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [done, setDone] = useState('')

  async function submit(e: FormEvent) {
    e.preventDefault()
    setError('')
    setDone('')
    if (newPassword && newPassword !== repeat) {
      setError('Новый пароль и его повтор не совпадают')
      return
    }
    setBusy(true)
    try {
      await updateOwnCredentials({
        currentPassword,
        newLogin: newLogin || undefined,
        newPassword: newPassword || undefined,
      })
      const me = await getMe()
      if (me) onUpdated(me)
      setDone('Учётные данные изменены; для следующего входа используйте новые.')
      setCurrentPassword(''); setNewLogin(''); setNewPassword(''); setRepeat('')
    } catch (err) {
      setError(apiError(err, 'Не удалось изменить учётные данные'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="app" data-testid="profile-page">
      <header>
        <div className="header-top">
          <h1>CARAVAN // PROFILE</h1>
          <div className="header-actions">
            <button className="link" data-testid="profile-nav-requests" onClick={() => navigate('/requests')}>← к рейсам</button>
            <UserBar user={user} onSignedOut={onSignedOut} />
          </div>
        </div>
      </header>
      <main>
        <form className="card" data-testid="profile-form" onSubmit={submit}>
          <h2>Мои учётные данные</h2>
          <p className="muted small" data-testid="profile-identity">{user.fullName} · {user.roleLabel} · логин {user.login}</p>
          {user.mustChangePassword && (
            <p role="status" data-testid="profile-must-change">Пароль выдал администратор — задайте собственный.</p>
          )}
          <label>Текущий пароль
            <input type="password" data-testid="profile-current-password" value={currentPassword} onChange={(e) => setCurrentPassword(e.target.value)}
                   required autoComplete="current-password" />
          </label>
          <label>Новый логин (необязательно)
            <input data-testid="profile-new-login" value={newLogin} onChange={(e) => setNewLogin(e.target.value)} autoComplete="off" />
          </label>
          <label>Новый пароль (необязательно)
            <input type="password" data-testid="profile-new-password" value={newPassword} onChange={(e) => setNewPassword(e.target.value)}
                   autoComplete="new-password" />
          </label>
          <label>Повтор нового пароля
            <input type="password" data-testid="profile-repeat-password" value={repeat} onChange={(e) => setRepeat(e.target.value)}
                   autoComplete="new-password" />
          </label>
          {error && <p className="error" role="alert" data-testid="profile-error">{error}</p>}
          {done && <p role="status" data-testid="profile-success">{done}</p>}
          <button type="submit" data-testid="profile-submit" disabled={busy}>{busy ? 'Сохраняем…' : 'Сохранить'}</button>
        </form>
      </main>
    </div>
  )
}
