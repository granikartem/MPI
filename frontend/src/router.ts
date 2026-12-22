type Listener = () => void

const listeners = new Set<Listener>()

function notify() {
  listeners.forEach((listener) => listener())
}

export function currentPath(): string {
  return window.location.pathname
}

export function navigate(path: string) {
  window.history.pushState({}, '', path)
  notify()
}

/** Редирект по роли: заменяет запись истории, чтобы «Назад» не возвращал на промежуточный экран. */
export function redirect(path: string) {
  window.history.replaceState({}, '', path)
  notify()
}

/** Query-параметры текущего адреса: например, {@code ?org=…&trip=…}. */
export function currentQuery(): URLSearchParams {
  return new URLSearchParams(window.location.search)
}

/** Адрес пути с query, полученной изменением текущей (pathname сохраняется переданный). */
export function withQuery(pathname: string, mutate: (query: URLSearchParams) => void): string {
  const query = currentQuery()
  mutate(query)
  const search = query.toString()
  return `${pathname}${search ? `?${search}` : ''}`
}

/** Меняет query текущего адреса без новой записи в истории (закрытие карточки, снятие параметра). */
export function replaceQuery(mutate: (query: URLSearchParams) => void) {
  const query = currentQuery()
  mutate(query)
  const search = query.toString()
  window.history.replaceState({}, '', `${window.location.pathname}${search ? `?${search}` : ''}`)
  notify()
}

export function subscribeRouter(listener: Listener) {
  listeners.add(listener)
  const onPopState = () => listener()
  window.addEventListener('popstate', onPopState)

  return () => {
    listeners.delete(listener)
    window.removeEventListener('popstate', onPopState)
  }
}
