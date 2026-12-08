import { useEffect, useState } from 'react'
import { getIncidentNotices, IncidentNotice } from '../operationsApi'
import { severityLabels } from './FieldOperations'

export default function IncidentNotices({ onOpenTrip }: { onOpenTrip: (id: string) => void }) {
  const [notices, setNotices] = useState<IncidentNotice[]>([])

  useEffect(() => {
    let active = true
    async function load() {
      try {
        const events = await getIncidentNotices()
        if (active) setNotices(events)
      } catch {
        return
      }
    }
    void load()
    const timer = window.setInterval(load, 15000)
    return () => { active = false; window.clearInterval(timer) }
  }, [])

  if (!notices.length) return null
  return <section className="card">
    <h3>Последние сообщения об инцидентах</h3>
    <ul aria-live="polite">{notices.map((notice) => (
      <li key={notice.eventId}>
        <button type="button" className="link" onClick={() => onOpenTrip(notice.requestId)}>
          {severityLabels[notice.severity]} · {notice.description}
        </button>
        {' · '}{new Date(notice.occurredAt).toLocaleString('ru-RU')}
      </li>
    ))}</ul>
  </section>
}
