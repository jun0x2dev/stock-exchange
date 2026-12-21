export type Side = 'BUY' | 'SELL'
export type OrderStatus = 'ACCEPTED' | 'OPEN' | 'PARTIALLY_FILLED' | 'FILLED' | 'CANCELED'

export type Role = 'CUSTOMER' | 'OPERATOR' | 'APPROVER' | 'AUDITOR'
export interface Me { loginId: string; role: Role }
export interface Stock {
  symbol: string; name: string; market: 'KOSPI' | 'KOSDAQ'; status: 'TRADABLE' | 'HALTED'
  basePrice: number; lastPrice: number; upperLimit: number; lowerLimit: number
  /** 수수료율과 지금 매도하면 내는 세율. 화면의 안내용이며 실제 금액은 서버가 계산한다. */
  feeRate: number; sellTaxRate: number | null
}
export interface Level { price: number; quantity: number }
export interface Book { symbol: string; lastSeq: number; bids: Level[]; asks: Level[] }
export interface Trade { seq: number; price: number; quantity: number; executedAt: string }
export interface Account { accountId: number; cashBalance: number; reservedCash: number; availableCash: number }
export interface Position {
  symbol: string; name: string; quantity: number; sellableQuantity: number; averagePrice: number
  totalCost: number; lastPrice: number; evaluation: number; unrealizedPnl: number; realizedPnl: number
}
export type OrderType = 'LIMIT' | 'MARKET'
export interface Order {
  /** 시장가의 가격은 체결 상한(매수 상한가, 매도 하한가)이다. */
  orderId: number; accountId: number; symbol: string; side: Side; orderType: OrderType; price: number; quantity: number
  filledQuantity: number; status: OrderStatus; cancelRequested: boolean; createdAt: string
}
export interface Execution {
  executionId: number; orderId: number; symbol: string; side: Side; price: number; quantity: number
  fee: number; tax: number; executedAt: string
}
export interface Ledger {
  ledgerId: number; type: 'DEPOSIT' | 'RESERVE' | 'RELEASE' | 'BUY' | 'SELL' | 'REVERSAL' | 'FEE' | 'TAX'
  cashDelta: number; reservedDelta: number; createdAt: string
}
/** 입금·입고 한 건. symbol이 있으면 amount는 수량이다. */
export interface Deposit { depositId: number; accountId: number; owner: string; symbol: string | null; amount: number; createdAt: string }
export type AdjustmentStatus = 'REQUESTED' | 'APPROVED' | 'REJECTED'
export interface Adjustment {
  adjustmentId: number; depositId: number; accountId: number; owner: string; symbol: string | null; amount: number
  reason: string; status: AdjustmentStatus; requester: string; decider: string | null; createdAt: string; decidedAt: string | null
}
export interface AuditVerification { valid: boolean; checked: number; anchors: number; problems: string[] }
export interface Reconciliation {
  runId: number; businessDate: string; trigger: 'SCHEDULED' | 'MANUAL'; status: 'PASSED' | 'FAILED'
  invariantViolations: number; auditProblems: number; auditChecked: number; startedAt: string; finishedAt: string
}
export interface ReconciliationDetail { run: Reconciliation; violations: { kind: string; detail: string }[] }
export interface FdsAlert {
  alertId: number; rule: 'SPOOFING' | 'MATCHED_TRADE' | 'LOGIN_ATTACK'; accountId: number | null; owner: string | null
  counterpartyId: number | null; counterparty: string | null; ip: string | null; symbol: string | null
  orderId: number | null; evidence: string; detectedAt: string
}
export interface ApiKey { keyId: string; createdAt: string; revokedAt: string | null }
export interface IssuedApiKey { keyId: string; secret: string }
export interface TotpEnrollment { secret: string; otpauthUri: string }
/** 연락처는 서버가 가린 값만 준다(예: 010-****-1234). */
export interface Profile { loginId: string; maskedPhone: string | null }
export interface Page<T> { items: T[]; nextCursor: number | null }
export interface PlaceOrder {
  accountId: number; symbol: string; side: Side; orderType: OrderType; price?: number; quantity: number
}
export interface Amend { amendId: number; orderId: number; price: number; remaining: number; status: 'REQUESTED' | 'APPLIED' | 'REJECTED' }

/** 서버가 거절한 요청. 처리 결과가 확실하다. */
export class ApiError extends Error {
  readonly code: string
  readonly status: number

  constructor(code: string, message: string, status: number) {
    super(message)
    this.code = code
    this.status = status
  }
}

/** 응답을 받지 못했거나 서버 오류라서 처리 여부를 알 수 없는 요청. */
export class UncertainError extends Error {}

/** 서버가 쿠키로 준 CSRF 토큰을 읽는다. */
function csrfToken(): string {
  const value = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.slice('XSRF-TOKEN='.length)
  return value ? decodeURIComponent(value) : ''
}

/** 공통 응답 형식을 벗겨 데이터를 반환한다. 변경 요청에는 CSRF 토큰을 붙인다. */
async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  let response: Response
  let body: { data: T; error: { code: string; message: string } | null }
  try {
    if (init.method && init.method !== 'GET') {
      // 첫 조회가 끝나기 전에 로그인하면 토큰이 아직 없으므로 먼저 받는다.
      if (!csrfToken()) await fetch('/api/v1/auth/me', { credentials: 'same-origin' })
      headers.set('X-XSRF-TOKEN', csrfToken())
    }
    response = await fetch(`/api/v1${path}`, { ...init, headers, credentials: 'same-origin' })
    body = await response.json()
  } catch {
    throw new UncertainError('서버와 연결하지 못했습니다.')
  }
  if (response.ok) return body.data
  if (response.status >= 500) throw new UncertainError(body.error?.message ?? '서버 오류가 발생했습니다.')
  throw new ApiError(body.error?.code ?? 'UNKNOWN', body.error?.message ?? '요청을 처리하지 못했습니다.', response.status)
}

/** 멱등키와 JSON 본문으로 변경을 요청한다. */
function post<T>(path: string, idempotencyKey: string, body: unknown): Promise<T> {
  return request<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': idempotencyKey },
    body: JSON.stringify(body),
  })
}

export const api = {
  me: () => request<Me>('/auth/me'),
  login: (loginId: string, password: string) =>
    request<Me>('/auth/login', { method: 'POST', body: new URLSearchParams({ loginId, password }) }),
  logout: () => request<null>('/auth/logout', { method: 'POST' }),
  stocks: () => request<Stock[]>('/stocks'),
  trades: (symbol: string) => request<Trade[]>(`/stocks/${encodeURIComponent(symbol)}/trades`),
  book: (symbol: string) => request<Book>(`/orderbooks/${encodeURIComponent(symbol)}`),
  accounts: () => request<Account[]>('/accounts'),
  positions: (accountId: number) => request<Position[]>(`/accounts/${accountId}/positions`),
  ledgers: (accountId: number, cursor: number | null) =>
    request<Page<Ledger>>(`/accounts/${accountId}/ledgers${cursor ? `?cursor=${cursor}` : ''}`),
  orders: (accountId: number, active: boolean) =>
    request<Page<Order>>(`/orders?accountId=${accountId}&active=${active}&size=50`),
  executions: (accountId: number) => request<Page<Execution>>(`/executions?accountId=${accountId}&size=50`),
  placeOrder: (key: string, body: PlaceOrder) => post<Order>('/orders', key, body),
  amendOrder: (key: string, orderId: number, price: number, remaining: number) =>
    request<Amend>(`/orders/${orderId}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
      body: JSON.stringify({ price, remaining }),
    }),
  cancelOrder: (orderId: number) => request<Order>(`/orders/${orderId}`, { method: 'DELETE' }),
  deposits: (cursor: number | null) => request<Page<Deposit>>(`/admin/deposits${cursor ? `?cursor=${cursor}` : ''}`),
  adjustments: (cursor: number | null) =>
    request<Page<Adjustment>>(`/admin/adjustments${cursor ? `?cursor=${cursor}` : ''}`),
  requestAdjustment: (depositId: number, reason: string) =>
    request<Adjustment>('/admin/adjustments', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ depositId, reason }),
    }),
  /** 승인에는 인증 앱의 코드가 필요하다. */
  decideAdjustment: (adjustmentId: number, approve: boolean, totpCode: string) =>
    request<Adjustment>(`/admin/adjustments/${adjustmentId}/${approve ? 'approval' : 'rejection'}`, {
      method: 'POST', headers: approve ? { 'X-Totp-Code': totpCode } : {},
    }),
  reconciliations: (cursor: number | null) =>
    request<Page<Reconciliation>>(`/admin/reconciliations${cursor ? `?cursor=${cursor}` : ''}`),
  reconciliation: (runId: number) => request<ReconciliationDetail>(`/admin/reconciliations/${runId}`),
  reconcile: () => request<Reconciliation>('/admin/reconciliations', { method: 'POST' }),
  fdsAlerts: (cursor: number | null) => request<Page<FdsAlert>>(`/admin/fds-alerts${cursor ? `?cursor=${cursor}` : ''}`),
  verifyAudit: () => request<AuditVerification>('/admin/audit/verification'),
  apiKeys: () => request<ApiKey[]>('/api-keys'),
  issueApiKey: (totpCode: string) => request<IssuedApiKey>('/api-keys', { method: 'POST', headers: { 'X-Totp-Code': totpCode } }),
  profile: () => request<Profile>('/profile'),
  changePhone: (phone: string) =>
    request<Profile>('/profile/phone', {
      method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ phone }),
    }),
  totp: () => request<{ enrolled: boolean }>('/totp'),
  enrollTotp: () => request<TotpEnrollment>('/totp', { method: 'POST' }),
  confirmTotp: (code: string) =>
    request<{ enrolled: boolean }>('/totp/confirmation', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ code }),
    }),
  revokeApiKey: (keyId: string) => request<null>(`/api-keys/${encodeURIComponent(keyId)}`, { method: 'DELETE' }),
  deposit: (key: string, accountId: number, amount: number) =>
    post<{ depositId: number }>(`/accounts/${accountId}/deposits`, key, { amount }),
}
