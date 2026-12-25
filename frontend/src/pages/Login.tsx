import { FormEvent, useState } from 'react'
import { CurrentUser, login as loginRequest } from '../api'

/**
 * UC-25 «Аутентификация»: единственный экран, доступный без сессии.
 * Саморегистрации нет — учётные записи заводит администратор организации (FR-27).
 */
export default function Login({ onSuccess, notice }: { onSuccess: (user: CurrentUser) => void; notice?: string | null }) {
  const [login, setLogin] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      onSuccess(await loginRequest(login.trim(), password))
    } catch (err: any) {
      setError(err?.response?.data?.message ?? 'Не удалось войти: сервер недоступен')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="app login-page" data-testid="login-page">
      <header>
        <div className="header-top">
          <h1>CARAVAN // DISPATCH TERMINAL</h1>
        </div>
        <div className="muted small">Доступ только для зарегистрированных пользователей</div>
      </header>

      <main>
        <form className="card login-card" data-testid="login-form" onSubmit={submit}>
          <h2>Вход в систему</h2>

          {notice && <div className="error" data-testid="login-session-expired" role="alert">{notice}</div>}

          <label>
            Логин
            <input
              data-testid="login-username"
              value={login}
              onChange={(e) => setLogin(e.target.value)}
              autoFocus
              autoComplete="username"
              required
            />
          </label>

          <label>
            Пароль
            <input
              data-testid="login-password"
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              autoComplete="current-password"
              required
            />
          </label>

          {error && <div className="error" data-testid="login-error" role="alert">{error}</div>}

          <button type="submit" data-testid="login-submit" disabled={busy || !login.trim() || !password}>
            {busy ? 'Проверяем…' : 'Войти'}
          </button>

          <p className="muted small" data-testid="login-hint">
            Учётную запись выдаёт администратор организации. Забыли пароль — обратитесь к нему же.
          </p>
        </form>
      </main>
    </div>
  )
}
