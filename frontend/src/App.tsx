import { useEffect, useState } from 'react'
import { CurrentUser, getMe } from './api'
import Console from './pages/Console'
import Landing from './pages/Landing'
import Login from './pages/Login'
import Organizations from './pages/Organizations'
import Profile from './pages/Profile'
import Users from './pages/Users'
import { currentPath, subscribeRouter } from './router'

export default function App() {
  const [path, setPath] = useState(currentPath())
  const [user, setUser] = useState<CurrentUser | null>(null)
  const [checked, setChecked] = useState(false)

  useEffect(() => subscribeRouter(() => setPath(currentPath())), [])

  // UC-25: при загрузке восстанавливаем сессию, если она ещё жива.
  useEffect(() => {
    getMe().then((me) => {
      setUser(me)
      setChecked(true)
    })
  }, [])

  if (!checked) {
    return <div className="app loading" data-testid="app-loading">Проверяем сессию…</div>
  }

  if (!user) {
    return <Login onSuccess={setUser} />
  }

  if (path === '/organizations') {
    // FR-25: консоль организаций — только для суперпользователя.
    return user.role === 'SUPERUSER' ? (
      <Organizations user={user} onSignedOut={() => setUser(null)} />
    ) : (
      <Console user={user} onSignedOut={() => setUser(null)} />
    )
  }

  if (path === '/profile') {
    return <Profile user={user} onSignedOut={() => setUser(null)} onUpdated={setUser} />
  }

  if (path === '/users') {
    return <Users user={user} onSignedOut={() => setUser(null)} />
  }

  if (path === '/requests') {
    return <Console user={user} onSignedOut={() => setUser(null)} />
  }

  return <Landing />
}
