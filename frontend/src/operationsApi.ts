import { api } from './api'

const trip = (id: string) => `/api/requests/${id}`

export type Kind = 'LOADED' | 'DEPARTED' | 'CHECKPOINT' | 'GATE' | 'INCIDENT'
export type Severity = 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL'
export type IncidentType = 'ATTACK' | 'BREAKDOWN' | 'CARGO_LOSS' | 'INJURY' | 'WEATHER' | 'OTHER'
export type RecoveryKind = 'EVACUATION' | 'SUPPORT' | 'REDELIVERY'

export interface RoutePoint { position: number; code: string; name: string }
export interface Gate { code: string; name: string; checkpointCode: string }
export interface Toll { gateCode: string; name: string; amount: number; currency: string; asOf: string }
export interface GateInput { code: string; amount?: number; currency?: string; receipt: string }
export interface GatePassage extends GateInput { name: string; tariffAsOf: string | null }
export interface Incident { type: IncidentType; severity: Severity; description: string; participants: string[] }

export interface EventInput {
  eventId: string
  kind: Kind
  occurredAt: string
  latitude: number
  longitude: number
  position?: number
  note?: string
  gate?: GateInput
  incident?: Incident
}

export interface FieldEvent extends Omit<EventInput, 'gate' | 'incident'> {
  actorId: string
  actorName: string
  point: RoutePoint | null
  gate: GatePassage | null
  incident: Incident | null
}

export interface Recovery {
  incidentId: string
  kind: RecoveryKind
  detail: string
  actorName: string
  createdAt: string
}

export interface ReceptionInput {
  quantities: number[]
  sealIntact: boolean
  sealCode: string
  note: string
  noReceivingWarehouseKeeper: boolean
}
export interface Reception {
  lines: { position: number; name: string; unit: string; expected: number; received: number }[]
  sealIntact: boolean
  sealCode: string
  matches: boolean
  note: string
  actorName: string
  receivedAt: string
  noReceivingWarehouseKeeper: boolean
}

export interface Operations {
  points: RoutePoint[]
  gates: Gate[]
  events: FieldEvent[]
  recoveries: Recovery[]
  reception: Reception | null
  mayReceive: boolean
}

export interface FinanceOverview {
  missing: string[]
  supplyKinds: string[]
  tollCurrencies: string[]
  tolls: GatePassage[]
  receptionRecorded: boolean
  report: {
    generatedAt: string
    entries: { label: string; amount: number; currency: string; rate: number | null; caps: number | null }[]
    totalCaps: number
  } | null
}

export interface IncidentNotice {
  requestId: string
  eventId: string
  severity: Severity
  description: string
  occurredAt: string
}

export const getOperations = (id: string, organizationId: string) =>
  api.get<Operations>(`${trip(id)}/operations`, { params: { organizationId } }).then((response) => response.data)
export const recordEvent = (id: string, input: EventInput) =>
  api.post<FieldEvent>(`${trip(id)}/events`, input).then((response) => response.data)
export const getToll = (id: string, code: string) =>
  api.get<Toll>(`${trip(id)}/ncr/tolls/${encodeURIComponent(code)}`).then((response) => response.data)
export const confirmToll = (id: string, eventId: string, input: GateInput) =>
  api.put<FieldEvent>(`${trip(id)}/events/${eventId}/toll`, input).then((response) => response.data)
export const requestRecovery = (id: string, incidentId: string, kind: RecoveryKind, detail: string) =>
  api.post<Recovery>(`${trip(id)}/incidents/${incidentId}/recovery`, { kind, detail }).then((response) => response.data)
export const receiveTrip = (id: string, input: ReceptionInput) =>
  api.post<Reception>(`${trip(id)}/reception`, input).then((response) => response.data)
export const getFinance = (id: string) =>
  api.get<FinanceOverview>(`${trip(id)}/finance-report`).then((response) => response.data)
export interface FinanceInput {
  deliveryFee?: { amount: number; currency: string }
  supplyPrices: Record<string, number>
  rates: Record<string, number>
  replace: boolean
}
/** UC-21: сформировать отчёт по введённым стоимости перевозки, ценам припасов и курсам. */
export const generateFinance = (id: string, input: FinanceInput) =>
  api.post<FinanceOverview>(`${trip(id)}/finance-report`, input).then((response) => response.data)
export const holotapeUrl = (id: string) => `${trip(id)}/finance-report/holotape`
export const getIncidentNotices = () =>
  api.get<IncidentNotice[]>('/api/requests/incident-notices').then((response) => response.data)
