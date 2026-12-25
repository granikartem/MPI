import axios from 'axios'

// withCredentials: сессионная кука UC-25 должна уходить на каждый запрос.
export const api = axios.create({ baseURL: '/', withCredentials: true })

/** Событие «сессия больше не действительна»: App сбрасывает шапку и показывает вход. */
export const SESSION_EXPIRED_EVENT = 'karavany:session-expired'

api.interceptors.response.use(
  (response) => response,
  (error) => {
    const status = error?.response?.status
    const url = String(error?.config?.url ?? '')
    const isAuthCall = url.includes('/api/auth/login') || url.includes('/api/auth/me')
    // 401 от рабочего запроса: старая вкладка/истёкшая сессия не должна оставаться
    // «полу-авторизованной» (шапка со старым ФИО + ошибка «Требуется вход в систему»).
    if (status === 401 && !isAuthCall && typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent(SESSION_EXPIRED_EVENT, {
        detail: { message: error?.response?.data?.message },
      }))
    }
    return Promise.reject(error)
  },
)

export interface HealthResponse {
  service: string
  timestamp: string
  postgres: string
  mongo: string
  status: string
}

export interface RouteOption {
  id: string
  code: string
  name: string
  segments: RouteSegment[]
}

export interface Checkpoint {
  code: string
  name: string
  /** Координаты условной карты Мохава: 0..100 запад→восток. */
  mapX?: number | null
  /** Координаты условной карты Мохава: 0..100 север→юг. */
  mapY?: number | null
}

export interface CaravanRequest {
  id: string
  organizationId: string | null
  origin: string
  destination: string
  departureDate: string
  cargoDescription: string | null
  cargoValueCaps: number
  routeCode: string | null
  routeName: string | null
  etaHours: number | null
  riskScore: number | null
  riskStatus: string
  recommendation: string | null
  status: string
  statusLabel: string
  createdAt: string | null
  departureTime?: string | null
  etaArrival?: string | null
  legacyInProgress?: boolean
}

export interface SegmentInput {
  fromCode: string
  toCode: string
  distanceKm: number
}

export interface RouteSegment extends SegmentInput {
  fromName: string
  toName: string
}

export interface RouteSelection {
  routeId?: string
  routeName?: string
  segments?: SegmentInput[]
  departureTime?: string
}

export interface CreateRequestBody extends RouteSelection {
  organizationId: string
  origin: string
  destination: string
  departureDate: string
  cargoDescription: string
  cargoValueCaps: number
}

export interface RequestDetail {
  request: CaravanRequest
  routeId: string | null
  template: boolean
  segments: RouteSegment[]
}

export type CrewRole = 'CARAVAN_MASTER' | 'GUARD' | 'MEDIC'
export interface Assignment { role: CrewRole; userId: string; extraGuard?: boolean }
export interface CrewMember extends Assignment { name: string; active: boolean; extraGuard: boolean }
export interface StaffMember {
  id: string
  name: string
  role: CrewRole
  active: boolean
  busyRequestId: string | null
  busyStatus: string | null
}
export interface Team { crew: CrewMember[]; missingRoles: CrewRole[] }
export interface CargoItem { name: string; quantity: number; unit: string; packaging: string; sealCode: string }
export interface Manifest { items: CargoItem[]; note: string }
export type SupplyKind = 'WATER' | 'FOOD' | 'AMMUNITION' | 'REPAIR_KIT' | 'MEDICAL'
export interface SupplyLine { kind: SupplyKind; quantity: number }
export interface SupplyBalance { kind: SupplyKind; reserved: number; available: number }
export interface DeliveryInput {
  eventId: string
  sealCode: string
  sealIntact: boolean
  recipient: string
  note: string
  deliveredAt: string
  latitude: number
  longitude: number
}
export interface Delivery extends DeliveryInput { actorId: string; sealMatches: boolean }
export interface Preparation {
  team: Team
  recommendation: { minimumGuards: number; requiresMedic: boolean; message: string } | null
  riskStatus: string
  manifest: Manifest | null
  supplies: SupplyBalance[]
  delivery: Delivery | null
}

export interface SegmentRisk {
  segment: string
  threatLevel: number
  threats: string[]
}

export interface RiskAssessment {
  requestId: string
  score: number | null
  status: string
  recommendation: string | null
  asOf: string | null
  computedAt: string
  threatSum: number
  base: number
  cargoFactor: number
  segments: SegmentRisk[]
}

export interface StatusTransition {
  to: string
  toLabel: string
  action: string
  roles: string[]
  reasonRequired: boolean
  blockedReason: string | null
}

export interface RequestStatusInfo {
  requestId: string
  status: string
  statusLabel: string
  terminal: boolean
  transitions: StatusTransition[]
}

export interface StatusHistoryEntry {
  id: string
  fromStatus: string | null
  fromLabel: string | null
  toStatus: string
  toLabel: string
  actorRole: string
  actorRoleLabel: string
  actorName: string | null
  reason: string | null
  occurredAt: string
}

export interface ChangeStatusBody {
  targetStatus: string
  reason?: string
}

export interface AttentionMark {
  code: string
  label: string
}

export interface RegistryRow {
  id: string
  routeCode: string | null
  routeName: string | null
  origin: string
  destination: string
  departureDate: string
  cargoDescription: string | null
  cargoValueCaps: number
  etaHours: number | null
  riskScore: number | null
  riskStatus: string
  riskLevel: string
  riskLevelLabel: string
  recommendation: string | null
  status: string
  statusLabel: string
  terminal: boolean
  lastStatusChangeAt: string | null
  lastStatusActorRole: string | null
  lastStatusActorRoleLabel: string | null
  lastStatusActorName: string | null
  lastStatusReason: string | null
  attention: AttentionMark[]
  createdAt: string
}

export interface RegistrySummary {
  active: number
  completed: number
  scopeTotal: number
  byStatus: Record<string, number>
  byRiskLevel: Record<string, number>
  byAttention: Record<string, number>
  attentionTotal: number
}

export interface TripRegistry {
  organizationId: string
  scope: string
  scopeLabel: string
  sort: string
  limit: number
  shown: number
  truncated: boolean
  generatedAt: string
  summary: RegistrySummary
  rows: RegistryRow[]
}

export interface RegistryQuery {
  scope?: string
  status?: string[]
  riskLevel?: string[]
  attentionOnly?: boolean
  sort?: string
  limit?: number
  query?: string
}

export interface FirstDispatcher {
  id: string
  fullName: string
  login: string
  role: string
  contactChannel: string | null
  active: boolean
  createdAt: string
}

export interface Organization {
  id: string
  tenantKey: string
  name: string
  subscriptionTier: string
  legalAddress: string | null
  primaryContact: string | null
  contactChannel: string | null
  region: string | null
  status: string
  createdAt: string
  userCount: number
  firstDispatcher: FirstDispatcher | null
  subscriptionStatus: 'ACTIVE' | 'EXPIRED' | 'BLOCKED'
  subscriptionStatusLabel: string
  subscriptionPeriodEnd: string | null
  hasDispatcher: boolean
}

export interface CreateFirstDispatcherBody {
  fullName: string
  login: string
  initialPassword: string
  contactChannel: string
}

export interface CreateOrganizationBody {
  name: string
  subscriptionTier: string
  legalAddress: string
  primaryContact: string
  contactChannel: string
  region: string
  firstDispatcher?: CreateFirstDispatcherBody
}

export interface CurrentUser {
  userId: string
  login: string
  fullName: string
  role: string
  roleLabel: string
  organizationId: string | null
  mustChangePassword: boolean
  organizationName?: string | null
}

/** UC-25: вход в систему. */
export const login = (login: string, password: string) =>
  api.post<CurrentUser>('/api/auth/login', { login, password }).then((r) => r.data)

/** UC-25: выход. */
export const logout = () => api.post('/api/auth/logout').then(() => undefined)

/** UC-25: текущая сессия; 401 означает, что входа не было. */
export const getMe = () =>
  api
    .get<CurrentUser>('/api/auth/me')
    .then((r) => r.data)
    .catch(() => null)

export const getHealth = () =>
  api.get<HealthResponse>('/api/health').then((r) => r.data)

export const getRoutes = () =>
  api.get<RouteOption[]>('/api/routes').then((r) => r.data)

export const getCheckpoints = () =>
  api.get<Checkpoint[]>('/api/checkpoints').then((r) => r.data)

export const getRequests = (organizationId?: string) =>
  api
    .get<CaravanRequest[]>('/api/requests', {
      params: organizationId ? { organizationId } : {},
    })
    .then((r) => r.data)

export const createRequest = (body: CreateRequestBody) =>
  api.post<CaravanRequest>('/api/requests', body).then((r) => r.data)

export const recalcRisk = (id: string, organizationId?: string | null) =>
  api.post<CaravanRequest>(`/api/requests/${id}/risk-score`, undefined, { params: { organizationId } }).then((r) => r.data)

export const getRisk = (id: string, organizationId?: string | null) =>
  api.get<RiskAssessment>(`/api/requests/${id}/risk`, { params: { organizationId } }).then((r) => r.data)

export const deleteRisk = (id: string, organizationId?: string | null) =>
  api.delete<CaravanRequest>(`/api/requests/${id}/risk`, { params: { organizationId } }).then((r) => r.data)

export const getStatusInfo = (id: string, organizationId?: string | null) =>
  api.get<RequestStatusInfo>(`/api/requests/${id}/status`, { params: { organizationId } }).then((r) => r.data)

export const getStatusHistory = (id: string, organizationId?: string | null) =>
  api.get<StatusHistoryEntry[]>(`/api/requests/${id}/status-history`, { params: { organizationId } }).then((r) => r.data)

export const changeStatus = (id: string, body: ChangeStatusBody) =>
  api.post<CaravanRequest>(`/api/requests/${id}/status`, body).then((r) => r.data)

export const getRequestDetail = (id: string, organizationId: string) =>
  api.get<RequestDetail>(`/api/requests/${id}`, { params: { organizationId } }).then((r) => r.data)

export const updateRoute = (id: string, selection: RouteSelection) =>
  api.put<CaravanRequest>(`/api/requests/${id}/route`, selection).then((r) => r.data)

export const updateCargoValue = (id: string, cargoValueCaps: number) =>
  api.put<CaravanRequest>(`/api/requests/${id}/cargo-value`, { cargoValueCaps }).then((r) => r.data)

export const getPreparation = (id: string, organizationId: string) =>
  api.get<Preparation>(`/api/requests/${id}/preparation`, { params: { organizationId } }).then((r) => r.data)

export const getStaff = (id: string) =>
  api.get<StaffMember[]>(`/api/requests/${id}/staff`).then((r) => r.data)

export const getOrganizationStaff = () =>
  api.get<StaffMember[]>('/api/staff').then((r) => r.data)

export const saveTeam = (id: string, assignments: Assignment[]) =>
  api.put<Team>(`/api/requests/${id}/team`, assignments).then((r) => r.data)

export const saveManifest = (id: string, manifest: Manifest) =>
  api.put<Manifest>(`/api/requests/${id}/manifest`, manifest).then((r) => r.data)

export const reserveSupplies = (id: string, supplies: SupplyLine[]) =>
  api.put<SupplyBalance[]>(`/api/requests/${id}/supplies`, supplies).then((r) => r.data)

export const receiveSupplies = (id: string, supply: SupplyLine) =>
  api.post<SupplyBalance[]>(`/api/requests/${id}/supplies/receipts`, supply).then((r) => r.data)

export const confirmDelivery = (id: string, delivery: DeliveryInput) =>
  api.post<Delivery>(`/api/requests/${id}/delivery`, delivery, { timeout: 8000 }).then((r) => r.data)

export function apiError(error: unknown, fallback: string): string {
  if (axios.isAxiosError(error)) {
    return error.response?.data?.message || error.response?.data?.detail || fallback
  }
  return error instanceof Error ? error.message : fallback
}

export const getRegistry = (organizationId: string, q: RegistryQuery = {}) =>
  api
    .get<TripRegistry>('/api/requests/registry', {
      params: { organizationId, ...q },
      paramsSerializer: { indexes: null },
    })
    .then((r) => r.data)

export const getOrganizations = () =>
  api.get<Organization[]>('/api/organizations').then((r) => r.data)

export const createOrganization = (body: CreateOrganizationBody) =>
  api.post<Organization>('/api/organizations', body).then((r) => r.data)

/** UC-33: первый диспетчер для организации, созданной без пользователей. */
export const assignFirstDispatcher = (organizationId: string, body: CreateFirstDispatcherBody) =>
  api.post<Organization>(`/api/organizations/${organizationId}/first-dispatcher`, body).then((r) => r.data)

export type SubscriptionAction = 'ACTIVATE' | 'RENEW' | 'CHANGE_TIER' | 'BLOCK'

export interface SubscriptionChange {
  action: SubscriptionAction
  tier?: string
  periodEnd?: string
}

export interface SubscriptionInfo {
  organizationId: string
  tier: string
  status: 'ACTIVE' | 'EXPIRED' | 'BLOCKED'
  statusLabel: string
  periodEnd: string | null
}

/** UC-34: активация, продление, смена уровня или блокировка подписки. */
export const changeSubscription = (organizationId: string, body: SubscriptionChange) =>
  api.patch<SubscriptionInfo>(`/api/organizations/${organizationId}/subscription`, body).then((r) => r.data)

export type UserRole = 'SUPERUSER' | 'DISPATCHER' | 'CARAVAN_MASTER' | 'WAREHOUSE_KEEPER' | 'GUARD' | 'MEDIC'

/** Роли, которые диспетчер вправе назначать (UC-26, UC-27). */
export const ASSIGNABLE_ROLES: { id: UserRole; label: string }[] = [
  { id: 'DISPATCHER', label: 'Диспетчер' },
  { id: 'CARAVAN_MASTER', label: 'Караван-мастер' },
  { id: 'WAREHOUSE_KEEPER', label: 'Кладовщик' },
  { id: 'GUARD', label: 'Охранник' },
  { id: 'MEDIC', label: 'Полевой медик' },
]

export interface UserAccount {
  id: string
  fullName: string
  login: string
  role: UserRole
  roleLabel: string
  contactChannel: string | null
  active: boolean
  mustChangePassword: boolean
  rateCaps: number | null
  lastLoginAt: string | null
  createdAt: string
}

export interface CreateUserBody {
  fullName: string
  role: UserRole
  login: string
  initialPassword: string
  contactChannel: string
}

const org = (organizationId?: string | null) => ({ params: organizationId ? { organizationId } : {} })

/** UC-26: пользователи организации (суперпользователь передаёт выбранную организацию). */
export const getUsers = (organizationId?: string | null) =>
  api.get<UserAccount[]>('/api/users', org(organizationId)).then((r) => r.data)

export const createUser = (body: CreateUserBody, organizationId?: string | null) =>
  api.post<UserAccount>('/api/users', { ...body, organizationId: organizationId ?? null }).then((r) => r.data)

/** UC-27: смена роли. */
export const changeUserRole = (id: string, role: UserRole, organizationId?: string | null) =>
  api.patch<UserAccount>(`/api/users/${id}/role`, { role }, org(organizationId)).then((r) => r.data)

/** UC-28: деактивация и восстановление доступа. */
export const deactivateUser = (id: string, organizationId?: string | null) =>
  api.post<UserAccount>(`/api/users/${id}/deactivate`, null, org(organizationId)).then((r) => r.data)

export const activateUser = (id: string, organizationId?: string | null) =>
  api.post<UserAccount>(`/api/users/${id}/activate`, null, org(organizationId)).then((r) => r.data)

/** UC-29: свои логин и пароль. */
export const updateOwnCredentials = (body: { currentPassword: string; newLogin?: string; newPassword?: string }) =>
  api.patch<UserAccount>('/api/users/me', body).then((r) => r.data)

/** UC-30: сброс учётных данных пользователя. */
export const resetUserCredentials = (
  id: string,
  body: { newLogin?: string; newPassword: string },
  organizationId?: string | null,
) => api.post<UserAccount>(`/api/users/${id}/reset-credentials`, body, org(organizationId)).then((r) => r.data)

/** UC-31: ставка сотрудника, крышек за сутки рейса. */
export const setUserRate = (id: string, rateCaps: number, organizationId?: string | null) =>
  api.patch<UserAccount>(`/api/users/${id}/rate`, { rateCaps }, org(organizationId)).then((r) => r.data)
