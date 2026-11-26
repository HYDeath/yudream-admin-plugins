export type CaptchaMode = 'online' | 'offline' | 'disabled'

/** GET /public/config */
export interface PublicConfig {
  required: boolean
  mode: CaptchaMode
  captchaId: string
  offlineDifficulty: number
  banned: boolean
}

/** POST /public/challenge */
export interface OfflineChallenge {
  challengeId?: string
  prefix?: string
  difficulty?: number
  ttlSeconds?: number
  whitelisted: boolean
}

/** POST /public/verify */
export interface VerifyResult {
  verified?: boolean
  ticketTtlMs?: number
  whitelisted?: boolean
  error?: string
  message?: string
  retryAfterSeconds?: number
}

export interface GeetestSettings {
  enabled: boolean
  captchaId: string
  captchaKeyConfigured: boolean
  offlineEnabled: boolean
  riskControlEnabled: boolean
  maxFailures: number
  banMinutes: number
  whitelistIps: string[]
  whitelistUuids: string[]
  validateTimeoutMs: number
  validateRetry: number
  validateEndpoint: string
  ticketTtlSeconds: number
  failureWindowMinutes: number
}

export interface AuditRecord {
  id?: string
  outcome?: string
  clientIp?: string
  reason?: string
  mode?: string
  ticketDigest?: string
  atMillis?: number | string
}

export interface AuditPage {
  records: AuditRecord[]
  total: number | string
  page: number | string
  size: number | string
}

export function errorMessage(error: unknown): string {
  if (typeof error === 'string') {
    return error
  }
  const candidate = error as { message?: string, response?: { data?: { message?: string } } } | null
  return candidate?.response?.data?.message || candidate?.message || '操作失败，请稍后再试'
}

/** 数字字段可能被宿主序列化成字符串，统一转 number。 */
export function toNumber(value: unknown, fallback = 0): number {
  const parsed = typeof value === 'number' ? value : Number(value)
  return Number.isFinite(parsed) ? parsed : fallback
}
