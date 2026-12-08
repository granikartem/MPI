import { useEffect, useState } from 'react'
import { apiError, CrewRole, getStaff, saveTeam, StaffMember, Team } from '../api'
import StaffDirectory, { CREW_ROLES } from './StaffDirectory'

const ROLES: Record<CrewRole, string> = {
  ...CREW_ROLES,
  GUARD: 'Капитан охраны',
}
const ROLE_IDS = Object.keys(ROLES) as CrewRole[]

export default function TeamSection({ id, team, mayEdit, onSaved }: {
  id: string
  team: Team
  mayEdit: boolean
  onSaved: () => void
}) {
  const [staff, setStaff] = useState<StaffMember[]>([])
  const [staffLoaded, setStaffLoaded] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [draft, setDraft] = useState<Partial<Record<CrewRole, string>> | null>(null)
  const [extraGuards, setExtraGuards] = useState<string[]>([])
  const [busy, setBusy] = useState(false)

  function loadStaff() {
    setError(null)
    return getStaff(id).then((people) => {
      setStaff(people)
      setStaffLoaded(true)
    }).catch((e) => setError(apiError(e, 'Не удалось загрузить список сотрудников')))
  }

  useEffect(() => { if (mayEdit) void loadStaff() }, [id, mayEdit])

  async function submit(e: React.FormEvent) {
    e.preventDefault()
    if (!draft) return
    setBusy(true)
    setError(null)
    try {
      await saveTeam(id, [
        ...ROLE_IDS.flatMap((role) => draft[role] ? [{ role, userId: draft[role] }] : []),
        ...extraGuards.map((userId) => ({ role: 'GUARD' as const, userId, extraGuard: true })),
      ])
      setDraft(null)
      onSaved()
      void loadStaff()
    } catch (e) {
      setError(apiError(e, 'Не удалось сохранить команду'))
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="trip-section">
      <h3>Команда рейса</h3>
      {team.crew.length > 0 ? (
        <ul>{team.crew.map((member) => <li key={member.userId}>
          {member.extraGuard ? 'Охранник' : ROLES[member.role]} · {member.name}{!member.active && ' · недоступен'}
        </li>)}</ul>
      ) : <p className="muted small">Сотрудники пока не назначены.</p>}
      {team.missingRoles.length > 0 && <p className="muted small">Обязательные роли: {team.missingRoles.map((role) => ROLES[role]).join(', ')}</p>}

      {mayEdit && draft === null && <button type="button" disabled={!staffLoaded}
        onClick={() => {
          setDraft(Object.fromEntries(team.crew.filter((member) => !member.extraGuard).map((member) => [member.role, member.userId])))
          setExtraGuards(team.crew.filter((member) => member.extraGuard).map((member) => member.userId))
        }}>
        Назначить сотрудников
      </button>}

      {draft !== null && (
        <form onSubmit={submit}>
          {ROLE_IDS.map((role) => (
            <label key={role}>
              {ROLES[role]}
              <select value={draft[role] ?? ''} disabled={busy}
                onChange={(e) => {
                  setDraft({ ...draft, [role]: e.target.value })
                  if (role === 'GUARD') setExtraGuards(extraGuards.filter((id) => id !== e.target.value))
                }}>
                <option value="">Не назначен</option>
                {staff.filter((person) => person.role === role
                  && (person.id === draft[role] || (person.active && !person.busyRequestId))).map((person) => (
                  <option value={person.id} key={person.id}>{person.name}</option>
                ))}
              </select>
            </label>
          ))}
          <fieldset>
            <legend>Дополнительная охрана</legend>
            {staff.filter((person) => person.role === 'GUARD' && person.id !== draft.GUARD
              && (extraGuards.includes(person.id) || (person.active && !person.busyRequestId))).map((person) => (
              <label className="check-row" key={person.id}>
                <input type="checkbox" checked={extraGuards.includes(person.id)} disabled={busy}
                  onChange={(e) => setExtraGuards(e.target.checked ? [...extraGuards, person.id]
                    : extraGuards.filter((id) => id !== person.id))} />
                {person.name}
              </label>
            ))}
          </fieldset>
          <div className="trip-actions">
            <button type="submit" disabled={busy}>Сохранить команду</button>
            <button type="button" className="link" disabled={busy} onClick={() => setDraft(null)}>Отмена</button>
          </div>
        </form>
      )}
      {mayEdit && (
        <details>
          <summary>Сотрудники организации</summary>
          {staffLoaded ? <StaffDirectory staff={staff} onReload={loadStaff}
            currentCrew={new Set(team.crew.map((member) => member.userId))} />
            : <button type="button" className="link" onClick={loadStaff}>Загрузить сотрудников</button>}
        </details>
      )}
      {error && <div role="alert" className="error">{error}</div>}
    </section>
  )
}
