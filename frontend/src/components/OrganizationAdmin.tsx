import { FormEvent, useState } from 'react'
import {
  apiError,
  assignFirstDispatcher,
  changeSubscription,
  Organization,
  SubscriptionAction,
} from '../api'
import { navigate } from '../router'

const ACTIONS: { id: SubscriptionAction; label: string }[] = [
  { id: 'ACTIVATE', label: 'Активировать' },
  { id: 'RENEW', label: 'Продлить' },
  { id: 'CHANGE_TIER', label: 'Сменить уровень' },
  { id: 'BLOCK', label: 'Заблокировать' },
]

/** UC-33 и UC-34: управление выбранной организацией в консоли суперпользователя. */
export default function OrganizationAdmin({ org, onChanged }: { org: Organization; onChanged: () => void }) {
  return (
    <div data-testid="org-admin">
      <button type="button" className="link" data-testid="org-admin-users" onClick={() => navigate(`/users?org=${org.id}`)}>
        Пользователи организации
      </button>
      {!org.hasDispatcher && <FirstDispatcherForm org={org} onDone={onChanged} />}
      <SubscriptionForm org={org} onDone={onChanged} />
    </div>
  )
}

function FirstDispatcherForm({ org, onDone }: { org: Organization; onDone: () => void }) {
  const [fullName, setFullName] = useState('')
  const [login, setLogin] = useState('')
  const [password, setPassword] = useState('')
  const [contact, setContact] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError('')
    try {
      await assignFirstDispatcher(org.id, {
        fullName, login, initialPassword: password, contactChannel: contact,
      })
      onDone()
    } catch (err) {
      setError(apiError(err, 'Не удалось назначить диспетчера'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form data-testid="org-admin-dispatcher-form" onSubmit={submit}>
      <h3>Первый диспетчер</h3>
      <input data-testid="org-admin-dispatcher-name" aria-label="ФИО" placeholder="ФИО" value={fullName} onChange={(e) => setFullName(e.target.value)} required />
      <input data-testid="org-admin-dispatcher-login" aria-label="Логин" placeholder="Логин" value={login} onChange={(e) => setLogin(e.target.value)} required autoComplete="off" />
      <input type="password" data-testid="org-admin-dispatcher-password" aria-label="Начальный пароль" placeholder="Начальный пароль, от 8 символов" value={password}
             onChange={(e) => setPassword(e.target.value)} required minLength={8} autoComplete="new-password" />
      <input data-testid="org-admin-dispatcher-contact" aria-label="Канал связи" placeholder="Канал связи" value={contact} onChange={(e) => setContact(e.target.value)} />
      {error && <p className="error" role="alert" data-testid="org-admin-dispatcher-error">{error}</p>}
      <button type="submit" data-testid="org-admin-dispatcher-submit" disabled={busy}>{busy ? 'Назначаем…' : 'Назначить диспетчера'}</button>
    </form>
  )
}

function SubscriptionForm({ org, onDone }: { org: Organization; onDone: () => void }) {
  const [action, setAction] = useState<SubscriptionAction>('RENEW')
  const [tier, setTier] = useState(org.subscriptionTier)
  const [periodEnd, setPeriodEnd] = useState(org.subscriptionPeriodEnd ?? '')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const needsDate = action === 'ACTIVATE' || action === 'RENEW'
  const needsTier = action === 'CHANGE_TIER' || action === 'ACTIVATE'

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError('')
    try {
      await changeSubscription(org.id, {
        action,
        tier: needsTier ? tier : undefined,
        periodEnd: needsDate ? periodEnd : undefined,
      })
      onDone()
    } catch (err) {
      setError(apiError(err, 'Не удалось изменить подписку'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form data-testid="org-admin-subscription-form" onSubmit={submit}>
      <h3 data-testid="org-admin-subscription-status">Подписка · {org.subscriptionStatusLabel}{org.subscriptionPeriodEnd ? ` до ${org.subscriptionPeriodEnd}` : ' (бессрочно)'}</h3>
      <select data-testid="org-admin-subscription-action" value={action} aria-label="Действие с подпиской" onChange={(e) => setAction(e.target.value as SubscriptionAction)}>
        {ACTIONS.map((a) => <option key={a.id} value={a.id}>{a.label}</option>)}
      </select>
      {needsTier && (
        <select data-testid="org-admin-subscription-tier" value={tier} aria-label="Уровень подписки" onChange={(e) => setTier(e.target.value)}>
          {['BASIC', 'STANDARD', 'PRO'].map((t) => <option key={t} value={t}>{t}</option>)}
        </select>
      )}
      {needsDate && (
        <input type="date" data-testid="org-admin-subscription-period-end" value={periodEnd} aria-label="Срок действия" onChange={(e) => setPeriodEnd(e.target.value)} required />
      )}
      {error && <p className="error" role="alert" data-testid="org-admin-subscription-error">{error}</p>}
      <button type="submit" data-testid="org-admin-subscription-submit" disabled={busy}>{busy ? 'Применяем…' : 'Применить'}</button>
    </form>
  )
}
