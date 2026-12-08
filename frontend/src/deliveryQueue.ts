import axios from 'axios'
import { useCallback, useEffect, useRef, useState } from 'react'
import { apiError, confirmDelivery, CurrentUser, DeliveryInput } from './api'

export interface QueuedDelivery {
  requestId: string
  data: DeliveryInput
  error?: string
}

function readQueue(prefix: string): QueuedDelivery[] {
  try {
    return Object.keys(window.localStorage).filter((key) => key.startsWith(prefix)).flatMap((key) => {
      try {
        const entry = JSON.parse(window.localStorage.getItem(key) ?? 'null') as QueuedDelivery | null
        return entry?.data?.eventId && key === prefix + entry.requestId ? [entry] : []
      } catch {
        return []
      }
    })
  } catch {
    return []
  }
}

export function useDeliveryQueue(user: CurrentUser, onSynced: () => void, hasPendingFieldEvents: (id: string) => boolean) {
  const prefix = `mpi.delivery.${user.userId}.`
  const [entries, setEntries] = useState<QueuedDelivery[]>(() => readQueue(prefix))
  const running = useRef(false)
  const refresh = useCallback(() => setEntries(readQueue(prefix)), [prefix])

  const flush = useCallback(async () => {
    if (user.role !== 'CARAVAN_MASTER' || !navigator.onLine || running.current) return
    running.current = true
    let synced = false
    try {
      for (const entry of readQueue(prefix)) {
        if (entry.error || hasPendingFieldEvents(entry.requestId)) continue
        const key = prefix + entry.requestId
        try {
          await confirmDelivery(entry.requestId, entry.data)
          window.localStorage.removeItem(key)
          synced = true
        } catch (e) {
          const status = axios.isAxiosError(e) ? e.response?.status : undefined
          if (status === 401) break
          if (status && [400, 403, 404, 409].includes(status)) {
            entry.error = apiError(e, 'Сервер отклонил подтверждение')
            window.localStorage.setItem(key, JSON.stringify(entry))
          }
        }
      }
    } finally {
      running.current = false
      refresh()
      if (synced) onSynced()
    }
  }, [prefix, user.role, refresh, onSynced, hasPendingFieldEvents])

  useEffect(() => {
    refresh()
    if (user.role !== 'CARAVAN_MASTER') return
    void flush()
    const timer = window.setInterval(() => { void flush() }, 15000)
    window.addEventListener('online', flush)
    window.addEventListener('storage', refresh)
    return () => {
      window.clearInterval(timer)
      window.removeEventListener('online', flush)
      window.removeEventListener('storage', refresh)
    }
  }, [user.role, flush, refresh])

  function enqueue(entry: QueuedDelivery) {
    const key = prefix + entry.requestId
    if (window.localStorage.getItem(key)) {
      throw new Error('В очереди уже есть подтверждение для этого рейса')
    }
    window.localStorage.setItem(key, JSON.stringify(entry))
    refresh()
    void flush()
  }

  function retry(entry: QueuedDelivery) {
    const { error, ...pending } = entry
    window.localStorage.setItem(prefix + entry.requestId, JSON.stringify(pending))
    refresh()
    void flush()
  }

  function discard(entry: QueuedDelivery) {
    window.localStorage.removeItem(prefix + entry.requestId)
    refresh()
  }

  return { entries, enqueue, retry, discard }
}

export type DeliveryQueue = ReturnType<typeof useDeliveryQueue>
