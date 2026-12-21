import { randomUUID } from 'node:crypto'
import {
  Api,
  DEFAULT_SEAL,
  NOVAC,
  PASSWORD,
  PRIMM,
  TEMPLATE_PRIMM_NOVAC,
  TestOrg,
  isoDatePlus,
} from './api'

export interface CreateRequestOptions {
  origin?: string
  destination?: string
  departureDate?: string
  departureTime?: string
  cargoDescription?: string
  cargoValueCaps?: number
  routeId?: string | null
  routeName?: string
  segments?: Array<{ fromCode: string; toCode: string; distanceKm: number }>
}

export interface EventOptions {
  occurredAt?: string
  latitude?: number
  longitude?: number
  position?: number
  note?: string
  gate?: { code: string; receipt?: string; amount?: number; currency?: string }
  incident?: {
    type: string
    severity: string
    description: string
    participants?: string[]
  }
  role?: string
}

/**
 * Готовит исходные данные рейса через публичный REST API.
 *
 * UI-тест проверяет только тот шаг, который соответствует прецеденту: всё, что «уже должно быть»
 * к началу сценария (команда, манифест, припасы, предыдущие статусы), создаётся здесь.
 * Каждый вызов работает с собственной организацией теста, поэтому тесты независимы.
 */
export class Seed {
  private readonly actors = new Map<string, Promise<Api>>()

  constructor(
    readonly admin: Api,
    readonly org: TestOrg,
  ) {}

  /** API-сессия пользователя организации в указанной роли. */
  actor(role: string): Promise<Api> {
    let pending = this.actors.get(role)
    if (!pending) {
      pending = Api.open().then((api) => api.login(this.org.logins[role], PASSWORD))
      this.actors.set(role, pending)
    }
    return pending
  }

  async dispose(): Promise<void> {
    for (const pending of this.actors.values()) {
      try {
        await (await pending).dispose()
      } catch {
        // сессия могла не создаться — не мешаем завершению теста
      }
    }
    this.actors.clear()
  }

  // ------------------------------------------------------------------ заявка, маршрут, ценность

  /** UC-1: заявка диспетчера (по шаблону Primm → Novac или с ручным маршрутом). */
  async createRequest(opts: CreateRequestOptions = {}): Promise<string> {
    const dispatcher = await this.actor('DISPATCHER')
    const body: Record<string, unknown> = {
      origin: opts.origin ?? 'Primm',
      destination: opts.destination ?? 'Novac',
      departureDate: opts.departureDate ?? isoDatePlus(3),
      departureTime: opts.departureTime ?? '08:00',
      cargoDescription: opts.cargoDescription ?? 'Ящики с консервами',
      cargoValueCaps: opts.cargoValueCaps ?? 1000,
    }
    if (opts.segments) {
      body.routeName = opts.routeName ?? 'Ручной маршрут E2E'
      body.segments = opts.segments
    } else {
      body.routeId = opts.routeId === undefined ? TEMPLATE_PRIMM_NOVAC : opts.routeId
      if (opts.routeName) body.routeName = opts.routeName
    }
    const created = await dispatcher.post('/api/requests', body, 201)
    return created.id
  }

  async updateRoute(requestId: string, selection: Record<string, unknown>): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.put(`/api/requests/${requestId}/route`, selection)
  }

  async setCargoValue(requestId: string, cargoValueCaps: number): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.put(`/api/requests/${requestId}/cargo-value`, { cargoValueCaps })
  }

  async recalcRisk(requestId: string): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.post(`/api/requests/${requestId}/risk-score`)
  }

  async clearRisk(requestId: string): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.delete(`/api/requests/${requestId}/risk`)
  }

  // ------------------------------------------------------------------ подготовка рейса

  async getPreparation(requestId: string): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.get(`/api/requests/${requestId}/preparation`)
  }

  async getStatus(requestId: string): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.get(`/api/requests/${requestId}/status`)
  }

  async getOperations(requestId: string): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.get(`/api/requests/${requestId}/operations`)
  }

  /**
   * UC-9: назначает команду, достаточную для выпуска: караван-мастер, капитан охраны и медик,
   * если его требует рекомендация по риску.
   */
  async assignMinimalTeam(requestId: string): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    const prep = await this.getPreparation(requestId)
    const rec = prep.recommendation
    const team: Array<Record<string, unknown>> = [
      { role: 'CARAVAN_MASTER', userId: this.org.userIds.CARAVAN_MASTER, extraGuard: false },
      { role: 'GUARD', userId: this.org.userIds.GUARD, extraGuard: false },
    ]
    if (rec?.requiresMedic) {
      team.push({ role: 'MEDIC', userId: this.org.userIds.MEDIC, extraGuard: false })
    }
    return dispatcher.put(`/api/requests/${requestId}/team`, team)
  }

  /** UC-11: груз-манифест из двух позиций с указанной пломбой. */
  async saveManifest(requestId: string, sealCode: string = DEFAULT_SEAL): Promise<any> {
    const keeper = await this.actor('WAREHOUSE_KEEPER')
    return keeper.put(`/api/requests/${requestId}/manifest`, {
      note: 'Манифест E2E',
      items: [
        { name: 'Ящики с консервами', quantity: 10, unit: 'шт.', packaging: 'ящик', sealCode },
        { name: 'Канистры с водой', quantity: 5, unit: 'шт.', packaging: 'канистра', sealCode },
      ],
    })
  }

  async receiveSupply(requestId: string, kind: string, quantity: number): Promise<any> {
    const keeper = await this.actor('WAREHOUSE_KEEPER')
    return keeper.post(`/api/requests/${requestId}/supplies/receipts`, { kind, quantity })
  }

  /** UC-13: приход 50 единиц каждого вида и резерв по 10 единиц под рейс. */
  async reserveStandardSupplies(requestId: string, perKind = 10): Promise<any> {
    const keeper = await this.actor('WAREHOUSE_KEEPER')
    const kinds = ['WATER', 'FOOD', 'AMMUNITION', 'MEDICAL']
    for (const kind of kinds) {
      await keeper.post(`/api/requests/${requestId}/supplies/receipts`, { kind, quantity: 50 })
    }
    return keeper.put(
      `/api/requests/${requestId}/supplies`,
      kinds.map((kind) => ({ kind, quantity: perKind })),
    )
  }

  /** Смена статуса через REST. По умолчанию для EN_ROUTE — караван-мастер, иначе диспетчер. */
  async changeStatus(requestId: string, targetStatus: string, reason?: string, role?: string): Promise<any> {
    const actorRole = role ?? (targetStatus === 'EN_ROUTE' ? 'CARAVAN_MASTER' : 'DISPATCHER')
    const api = await this.actor(actorRole)
    return api.post(`/api/requests/${requestId}/status`, { targetStatus, reason })
  }

  /** Команда, манифест, припасы и перевод DRAFT → READY диспетчером. */
  async makeReady(requestId: string, seal: string = DEFAULT_SEAL): Promise<void> {
    await this.assignMinimalTeam(requestId)
    await this.saveManifest(requestId, seal)
    await this.reserveStandardSupplies(requestId)
    await this.changeStatus(requestId, 'READY', 'Рейс укомплектован')
  }

  /** Новая заявка Primm → Novac, доведённая до READY. */
  async readyRequest(opts: CreateRequestOptions & { seal?: string } = {}): Promise<string> {
    const id = await this.createRequest(opts)
    await this.makeReady(id, opts.seal ?? DEFAULT_SEAL)
    return id
  }

  // ------------------------------------------------------------------ полевые события

  async recordEvent(requestId: string, kind: string, opts: EventOptions = {}): Promise<any> {
    const api = await this.actor(opts.role ?? 'CARAVAN_MASTER')
    const body: Record<string, unknown> = {
      eventId: randomUUID(),
      kind,
      occurredAt: opts.occurredAt ?? new Date().toISOString(),
      latitude: opts.latitude ?? PRIMM.latitude,
      longitude: opts.longitude ?? PRIMM.longitude,
    }
    if (opts.position !== undefined) body.position = opts.position
    if (opts.note !== undefined) body.note = opts.note
    if (opts.gate !== undefined) body.gate = opts.gate
    if (opts.incident !== undefined) body.incident = { participants: [], ...opts.incident }
    return api.post(`/api/requests/${requestId}/events`, body)
  }

  /** LOADED (сейчас − 2 мин) и DEPARTED (сейчас − 1 мин) под караван-мастером → EN_ROUTE. */
  async depart(requestId: string): Promise<any> {
    const now = Date.now()
    await this.recordEvent(requestId, 'LOADED', {
      occurredAt: new Date(now - 120_000).toISOString(),
    })
    return this.recordEvent(requestId, 'DEPARTED', {
      occurredAt: new Date(now - 60_000).toISOString(),
    })
  }

  async quoteToll(requestId: string, gateCode: string): Promise<any> {
    const master = await this.actor('CARAVAN_MASTER')
    return master.get(`/api/requests/${requestId}/ncr/tolls/${gateCode}`)
  }

  async confirmToll(requestId: string, eventId: string, gate: Record<string, unknown>): Promise<any> {
    const master = await this.actor('CARAVAN_MASTER')
    return master.put(`/api/requests/${requestId}/events/${eventId}/toll`, gate)
  }

  /**
   * Провести КПП: записать событие GATE и подтвердить пошлину по тарифу NCR.
   * Тарифы заглушки: MOJAVE_OUTPOST — 80, CAMP_SEARCHLIGHT — 120, HOOVER_DAM — 240 CAPS.
   */
  async passGate(
    requestId: string,
    gateCode = 'CAMP_SEARCHLIGHT',
    amount = 120,
    currency = 'CAPS',
    receipt = 'E2E-RCPT-1',
  ): Promise<any> {
    const event = await this.recordEvent(requestId, 'GATE', { gate: { code: gateCode, receipt } })
    return this.confirmToll(requestId, event.eventId, { code: gateCode, amount, currency, receipt })
  }

  async requestRecovery(requestId: string, incidentId: string, kind: string, detail: string): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.post(`/api/requests/${requestId}/incidents/${incidentId}/recovery`, { kind, detail })
  }

  // ------------------------------------------------------------------ доставка, приёмка, финансы

  async deliverTrip(
    requestId: string,
    opts: { seal?: string; sealIntact?: boolean; recipient?: string; note?: string; deliveredAt?: string } = {},
  ): Promise<any> {
    const master = await this.actor('CARAVAN_MASTER')
    return master.post(`/api/requests/${requestId}/delivery`, {
      eventId: randomUUID(),
      sealCode: opts.seal ?? DEFAULT_SEAL,
      sealIntact: opts.sealIntact ?? true,
      recipient: opts.recipient ?? 'Склад Novac',
      note: opts.note ?? '',
      deliveredAt: opts.deliveredAt ?? new Date().toISOString(),
      latitude: NOVAC.latitude,
      longitude: NOVAC.longitude,
    })
  }

  /** Приёмка кладовщиком: количества равны манифесту, пломба целая. */
  async receiveTrip(requestId: string, seal: string = DEFAULT_SEAL): Promise<any> {
    const keeper = await this.actor('WAREHOUSE_KEEPER')
    const prep = await this.getPreparation(requestId)
    const quantities = (prep.manifest?.items ?? []).map((item: any) => item.quantity)
    return keeper.post(`/api/requests/${requestId}/reception`, {
      quantities,
      sealIntact: true,
      sealCode: seal,
      note: '',
      noReceivingWarehouseKeeper: false,
    })
  }

  async closeTrip(requestId: string, reason = 'Рейс завершён'): Promise<any> {
    return this.changeStatus(requestId, 'CLOSED', reason)
  }

  /** Полный цикл: DRAFT → READY → EN_ROUTE → DELIVERED → приёмка → CLOSED. */
  async completeTrip(input: string | (CreateRequestOptions & { seal?: string }), seal: string = DEFAULT_SEAL): Promise<string> {
    const id = typeof input === 'string' ? input : await this.readyRequest(input)
    await this.depart(id)
    await this.deliverTrip(id, { seal })
    await this.receiveTrip(id, seal)
    await this.closeTrip(id)
    return id
  }

  /** Рейс в статусе DELIVERED (после подтверждения доставки, до приёмки). */
  async deliveredRequest(opts: CreateRequestOptions & { seal?: string } = {}): Promise<string> {
    const id = await this.readyRequest(opts)
    await this.depart(id)
    await this.deliverTrip(id, { seal: opts.seal ?? DEFAULT_SEAL })
    return id
  }

  /** Закрытый рейс (для архива, финансового отчёта, экспорта). */
  async closedRequest(opts: CreateRequestOptions & { seal?: string } = {}): Promise<string> {
    return this.completeTrip(opts)
  }

  /** Ставки всем участникам команды (UC-31) — нужны для финансового отчёта. */
  async setCrewRates(requestId: string, rateCaps: number): Promise<void> {
    const dispatcher = await this.actor('DISPATCHER')
    const prep = await this.getPreparation(requestId)
    for (const member of prep.team.crew) {
      await dispatcher.patch(`/api/users/${member.userId}/rate`, { rateCaps })
    }
  }

  async generateFinance(requestId: string, input: Record<string, unknown>): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.post(`/api/requests/${requestId}/finance-report`, input)
  }

  // ------------------------------------------------------------------ учётные записи

  async createUser(role: string, login: string, fullName = `Пользователь ${login}`): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.post('/api/users', {
      fullName,
      role,
      login,
      initialPassword: PASSWORD,
      contactChannel: 'e2e@karavany.test',
    }, 201)
  }

  async setRate(userId: string, rateCaps: number): Promise<any> {
    const dispatcher = await this.actor('DISPATCHER')
    return dispatcher.patch(`/api/users/${userId}/rate`, { rateCaps })
  }
}
