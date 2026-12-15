import { useState } from 'react'
import { CrewRole, StaffMember } from '../api'
import { statusLabel } from './StatusBadge'

export const CREW_ROLES: Record<CrewRole, string> = {
  CARAVAN_MASTER: 'Караван-мастер',
  GUARD: 'Охрана',
  MEDIC: 'Полевой медик',
}

export default function StaffDirectory({ staff, onReload, currentCrew, testIdPrefix = 'staff' }: {
  staff: StaffMember[]
  onReload: () => void
  currentCrew?: Set<string>
  /** Префикс data-testid: экран, на котором показан справочник сотрудников. */
  testIdPrefix?: string
}) {
  const tid = (name: string) => `${testIdPrefix}-${name}`
  const [role, setRole] = useState('')
  const [onlyFree, setOnlyFree] = useState(false)
  const free = (person: StaffMember) => person.active && !person.busyRequestId && !currentCrew?.has(person.id)
  const filtered = staff.filter((person) => (!role || person.role === role) && (!onlyFree || free(person)))

  return (
    <>
      <div className="trip-actions">
        <label>Роль <select data-testid={tid('filter-role')} value={role} onChange={(e) => setRole(e.target.value)}>
          <option value="">Все роли</option>
          {Object.entries(CREW_ROLES).map(([key, title]) => <option key={key} value={key}>{title}</option>)}
        </select></label>
        <label className="check-row"><input type="checkbox" data-testid={tid('filter-free')} checked={onlyFree}
          onChange={(e) => setOnlyFree(e.target.checked)} />Только свободные</label>
        <button type="button" className="link" data-testid={tid('reload')} onClick={onReload}>Обновить</button>
      </div>
      {filtered.length > 0 ? (
        <div className="registry-table"><table className="inner" data-testid={tid('table')}>
          <thead><tr><th>Сотрудник</th><th>Роль</th><th>Занятость</th></tr></thead>
          <tbody>{filtered.map((person) => <tr key={person.id} data-testid={tid(`row-${person.id}`)}>
            <td data-testid={tid(`name-${person.id}`)}>{person.name}</td><td data-testid={tid(`role-${person.id}`)}>{CREW_ROLES[person.role]}</td>
            <td data-testid={tid(`busy-${person.id}`)}>{!person.active ? 'Неактивен' : person.busyStatus ? statusLabel(person.busyStatus)
              : currentCrew?.has(person.id) ? 'На этом рейсе' : 'Свободен'}</td>
          </tr>)}</tbody>
        </table></div>
      ) : <p className="muted small" data-testid={tid('empty')}>По этому отбору сотрудники не найдены.</p>}
    </>
  )
}
