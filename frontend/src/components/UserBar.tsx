import { CurrentUser, logout } from '../api'
import { navigate } from '../router'

/** UC-25: кто вошёл и кнопка выхода — одинаково на всех экранах. */
export default function UserBar({ user, onSignedOut }: { user: CurrentUser; onSignedOut: () => void }) {
  async function signOut() {
    try {
      await logout()
    } finally {
      navigate('/')
      onSignedOut()
    }
  }

  return (
    <span className="user-bar" data-testid="user-bar">
      <span className="muted small" data-testid="user-bar-name">
        {user.fullName} · {user.roleLabel}
      </span>
      <button className="link" data-testid="user-bar-profile" onClick={() => navigate('/profile')}>
        {user.mustChangePassword ? 'профиль — смените пароль' : 'профиль'}
      </button>
      <button className="link" data-testid="user-bar-logout" onClick={signOut}>
        выход
      </button>
    </span>
  )
}
