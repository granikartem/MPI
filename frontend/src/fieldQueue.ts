import axios from 'axios'
import { useCallback, useEffect, useRef, useState } from 'react'
import { apiError, CurrentUser } from './api'
import { EventInput, recordEvent } from './operationsApi'

interface QueuedEvent {
  requestId: string
  input: EventInput
  queuedAt: number
  error?: string
}

function readQueue(prefix: string): QueuedEvent[] {
  try {
    return Object.keys(window.localStorage).filter((key) => key.startsWith(prefix)).flatMap((key) => {
      try {
        const entry = JSON.parse(window.localStorage.getItem(key) ?? 'null') as QueuedEvent | null
        return entry?.input?.eventId && key === prefix + entry.input.eventId ? [entry] : []
      } catch {
        return []
      }
    }).sort((a, b) => a.queuedAt - b.queuedAt)
  } catch {
    return []
  }
}

export function useFieldQueue(user: CurrentUser, onSynced: () => void) {
  const prefix = `mpi.field.${user.userId}.`
  const [entries, setEntries] = useState(() => readQueue(prefix))
  const running = useRef(false)
  const refresh = useCallback(() => setEntries(readQueue(prefix)), [prefix])
  const hasPending = useCallback((requestId: string) => readQueue(prefix)
    .some((entry) => entry.requestId === requestId), [prefix])

  const flush = useCallback(async () => {
    if (!navigator.onLine || running.current) return
    running.current = true
    let synced = false
    const paused = new Set<string>()
    try {
      for (const entry of readQueue(prefix)) {
        if (entry.error || paused.has(entry.requestId)) {
          paused.add(entry.requestId)
          continue
        }
        const key = prefix + entry.input.eventId
        try {
          await recordEvent(entry.requestId, entry.input)
          window.localStorage.removeItem(key)
          synced = true
        } catch (e) {
          const status = axios.isAxiosError(e) ? e.response?.status : undefined
          if (status === 401) break
          if (status && [400, 403, 404, 409].includes(status)) {
            entry.error = apiError(e, 'Событие отклонено')
            window.localStorage.setItem(key, JSON.stringify(entry))
          }
          paused.add(entry.requestId)
        }
      }
    } finally {
      running.current = false
      refresh()
      if (synced) onSynced()
    }
  }, [prefix, refresh, onSynced])

  useEffect(() => {
    refresh()
    if (!['CARAVAN_MASTER', 'GUARD', 'MEDIC'].includes(user.role)) return
    const sync = () => { void flush().catch(refresh) }
    sync()
    const timer = window.setInterval(sync, 15000)
    window.addEventListener('online', sync)
    window.addEventListener('storage', refresh)
    return () => {
      window.clearInterval(timer)
      window.removeEventListener('online', sync)
      window.removeEventListener('storage', refresh)
    }
  }, [user.role, flush, refresh])

  function enqueue(requestId: string, input: EventInput) {
    const queue = readQueue(prefix)
    const queuedAt = Math.max(Date.now(), (queue[queue.length - 1]?.queuedAt ?? 0) + 1)
    window.localStorage.setItem(prefix + input.eventId, JSON.stringify({ requestId, input, queuedAt }))
    refresh()
    void flush().catch(refresh)
  }

  function retry(entry: QueuedEvent) {
    const { error, ...pending } = entry
    window.localStorage.setItem(prefix + entry.input.eventId, JSON.stringify(pending))
    refresh()
    void flush().catch(refresh)
  }

  function discard(entry: QueuedEvent) {
    window.localStorage.removeItem(prefix + entry.input.eventId)
    refresh()
    void flush().catch(refresh)
  }

  return { entries, enqueue, retry, discard, hasPending }
}

export type FieldQueue = ReturnType<typeof useFieldQueue>
