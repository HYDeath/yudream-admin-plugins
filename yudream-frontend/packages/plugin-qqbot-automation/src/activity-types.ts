export interface ActivityPolicy {
  connectionId: string
  channelId: string
  enabled: boolean
  whitelistMode: boolean
  whitelistUserIds: string[]
  pushTime: string
  timeZone: string
  timeoutDays: number
  retentionDays: number
  alertTemplate: string
}

export interface ActivityPolicyView {
  policy: ActivityPolicy
  inherited: boolean
  memberLabels: Record<string, string>
}

export interface ActivityMember {
  id: string
  nickname: string
  alias: string
  status: 'ACTIVE' | 'INACTIVE' | 'UNOBSERVED'
  firstObservedAt: string
  lastSeenAt: string
  lastSeenSource: string
  silentDays: number
  whitelisted: boolean
}

export interface ActivityMemberOption { id: string; name: string }

export interface ActivityMembersPage {
  records: ActivityMember[]
  total: number
  summary: { total: number; active: number; inactive: number; unobserved: number }
  syncedAt: string
  syncError: string
  rosterWarning?: string
  enabled: boolean
}

export interface ActivityRun {
  id: string
  connectionId: string
  channelId: string
  trigger: 'MANUAL' | 'SCHEDULED'
  scheduledDate: string
  pushTime: string
  timeZone: string
  status: 'QUEUED' | 'CHECKING' | 'SENDING' | 'SENT' | 'EMPTY' | 'FAILED' | 'UNKNOWN'
  attempts: number
  createdAt: number
  updatedAt: number
  nextRetryAt: number
  inactiveCount: number
  error: string
  messageIds: string[]
}

export function emptyActivityPolicy(): ActivityPolicy {
  return {
    connectionId: '', channelId: '', enabled: false, whitelistMode: false, whitelistUserIds: [],
    pushTime: '09:00', timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC',
    timeoutDays: 1, retentionDays: 90,
    alertTemplate: '{nickname} 已连续 {days} 天未发言（最后发言：{last_seen}）',
  }
}

export function activityTime(value: string | number) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '尚未记录'
}

export function activityError(cause: unknown, fallback = '操作未完成，请稍后重试') {
  if (cause && typeof cause === 'object') {
    const data = (cause as { response?: { data?: unknown } }).response?.data
    if (typeof data === 'string' && data.trim()) return data
    if (data && typeof data === 'object') {
      const error = data as { message?: unknown; error?: unknown }
      if (typeof error.message === 'string') return error.message
      if (typeof error.error === 'string') return error.error
    }
  }
  return cause instanceof Error && cause.message ? cause.message : fallback
}
