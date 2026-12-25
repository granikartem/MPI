import { useEffect, useState } from 'react'
import { CurrentUser, getMe, SESSION_EXPIRED_EVENT } from './api'
import Console from './pages/Console'
import Landing from './pages/Landing'
import Login from './pages/Login'
import Organizations from './pages/Organizations'
import Profile from './pages/Profile'
import Users from './pages/Users'
import { currentPath, redirect, subscribeRouter } from './router'

/** UC-25, шаг 5: стартовый интерфейс роли после входа с общего адреса /login. */
function roleInterface(user: CurrentUser): string {
  return user.role === 'SUPERUSER' ? '/organizations' : '/requests'
}

/**
 * Куда роль может попасть напрямую. Стартовая страница с выбором «терминал диспетчера /
 * консоль организаций» — только для суперпользователя: остальным выбор не нужен, они
 * работают в своём терминале рейсов. `/organizations` для остальных — по-прежнему их консоль
 * рейсов (доступа к консоли организаций нет, FR-25); `/users` сам показывает «Недоступно».
 */
const NON_SUPERUSER_PATHS = new Set(['/requests', '/profile', '/users', '/organizations'])

export default function App() {
  const [path, setPath] = useState(currentPath())
  const [user, setUser] = useState<CurrentUser | null>(null)
  const [checked, setChecked] = useState(false)
  const [sessionNotice, setSessionNotice] = useState<string | null>(null)

  useEffect(() => subscribeRouter(() => setPath(currentPath())), [])

  // UC-25: при загрузке восстанавливаем сессию, если она ещё жива.
  useEffect(() => {
    getMe().then((me) => {
      setUser(me)
      setChecked(true)
    })
  }, [])

  // Сессия истекла/инвалидирована, пока вкладка была открыта: любой API-запрос получил 401.
  // Сбрасываем устаревшую шапку и показываем экран входа с объяснением.
  useEffect(() => {
    const onExpired = (event: Event) => {
      const detail = (event as CustomEvent<{ message?: string }>).detail
      const message = detail?.message
      setUser(null)
      setSessionNotice(message && message !== 'Требуется вход в систему'
        ? message
        : 'Сессия истекла или была завершена. Войдите заново.')
    }
    window.addEventListener(SESSION_EXPIRED_EVENT, onExpired)
    return () => window.removeEventListener(SESSION_EXPIRED_EVENT, onExpired)
  }, [])

  function signedOut() {
    setSessionNotice(null)
    setUser(null)
  }

  // /login — общий адрес входа: с активной сессией он ведёт в интерфейс роли, а не на стартовую страницу.
  // Стартовая `/` с выбором консолей — только суперпользователю: остальные роли сразу попадают в /requests.
  useEffect(() => {
    if (!user) return
    if (path === '/login') {
      redirect(roleInterface(user))
    } else if (user.role !== 'SUPERUSER' && !NON_SUPERUSER_PATHS.has(path)) {
      redirect('/requests')
    }
  }, [user, path])

  if (!checked) {
    return <div className="app loading" data-testid="app-loading">Проверяем сессию…</div>
  }

  if (!user) {
    return (
      <Login
        notice={sessionNotice}
        onSuccess={(me) => {
          setSessionNotice(null)
          setUser(me)
          // Вход с /login открывает доступный роли интерфейс; вход с конкретного экрана оставляет на нём.
          if (path === '/login') redirect(roleInterface(me))
        }}
      />
    )
  }

  if (path === '/login') {
    return <div className="app loading" data-testid="login-redirect">Открываем интерфейс роли…</div>
  }

  if (path === '/organizations') {
    // FR-25: консоль организаций — только для суперпользователя.
    return user.role === 'SUPERUSER' ? (
      <Organizations user={user} onSignedOut={signedOut} />
    ) : (
      <Console user={user} onSignedOut={signedOut} />
    )
  }

  if (path === '/profile') {
    return <Profile user={user} onSignedOut={signedOut} onUpdated={setUser} />
  }

  if (path === '/users') {
    return <Users user={user} onSignedOut={signedOut} />
  }

  if (path === '/requests') {
    return <Console user={user} onSignedOut={signedOut} />
  }

  // Сюда доходят только суперпользователь (стартовая с выбором и неизвестные адреса) и
  // короткий кадр редиректа остальных ролей на /requests.
  return user.role === 'SUPERUSER'
    ? <Landing />
    : <div className="app loading" data-testid="role-redirect">Открываем терминал рейсов…</div>
}
