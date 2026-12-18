export interface Option {
  id: string
  name: string
  platform?: string | null
  protocol?: string | null
  alias?: string
  sourceName?: string
}

export function shortGroupId(id: string) {
  if (!id) return ''
  return id.length > 12 ? `${id.slice(0, 6)}…${id.slice(-4)}` : id
}

export function formatGroupLabel(item: { id: string, name?: string, alias?: string, sourceName?: string }) {
  const alias = item.alias?.trim()
  const source = item.sourceName?.trim() || (item.name && item.name !== item.id ? item.name.trim() : '')
  const shortId = shortGroupId(item.id)
  if (alias) return source && source !== alias ? `${alias}（${source}）` : `${alias}（${shortId}）`
  if (source) return `${source}（${shortId}）`
  return shortId || item.id
}

export interface AiModelOption {
  code: string
  name: string
}

export interface AiProviderOption {
  code: string
  name: string
  models: AiModelOption[]
}

export interface MuteLevel {
  level: number
  minSeconds: number
  maxSeconds: number
}

export function defaultMuteLevels(): MuteLevel[] {
  return [
    { level: 1, minSeconds: 60, maxSeconds: 600 },
    { level: 2, minSeconds: 600, maxSeconds: 3600 },
    { level: 3, minSeconds: 3600, maxSeconds: 86400 },
  ]
}

export interface GroupDiagnostics {
  policy: AutomationPolicy
  protocol: string
  botRole: string
  receiveMessages: string
  joinRequestsReadable: boolean
  issues: string[]
}

export interface AutomationPolicy {
  connectionId: string
  channelId: string
  enabled: boolean
  mediaEnabled: boolean
  mediaProviderEndpoint: string
  joinVerificationEnabled: boolean
  websiteApprovalRequired: boolean
  /** 仅 @ 时响应：未 @ 机器人的群消息不送 AI。 */
  aiMentionOnly: boolean
  approvedAnswers: string[]
  rejectedAnswers: string[]
  aiFallbackEnabled: boolean
  failClosed: boolean
  providerCode: string
  modelCode: string
  riskMonitorEnabled: boolean
  riskBatchSize: number
  riskAlertConfidence: number
  riskAlertGroup: boolean
  riskAlertAdmin: boolean
  riskAlertAdminUserIds: string[]
  riskAlertGroupChannelId: string
  riskMuteEnabled: boolean
  riskMuteLowConfidence: number
  riskMuteLowSeconds: number
  riskMuteHighConfidence: number
  riskMuteHighSeconds: number
  muteCommandEnabled: boolean
  muteCommandLevels: MuteLevel[]
  community: CommunitySettings
}

export interface AutomationPolicyOverride {
  connectionId: string
  channelId: string
  enabled: boolean | null
  mediaEnabled: boolean | null
  mediaProviderEndpoint: string | null
  joinVerificationEnabled: boolean | null
  websiteApprovalRequired: boolean | null
  aiMentionOnly: boolean | null
  approvedAnswers: string[] | null
  rejectedAnswers: string[] | null
  aiFallbackEnabled: boolean | null
  failClosed: boolean | null
  providerCode: string | null
  modelCode: string | null
  riskMonitorEnabled: boolean | null
  riskBatchSize: number | null
  riskAlertConfidence: number | null
  riskAlertGroup: boolean | null
  riskAlertAdmin: boolean | null
  riskAlertAdminUserIds: string[] | null
  riskAlertGroupChannelId: string | null
  riskMuteEnabled: boolean | null
  riskMuteLowConfidence: number | null
  riskMuteLowSeconds: number | null
  riskMuteHighConfidence: number | null
  riskMuteHighSeconds: number | null
  muteCommandEnabled: boolean | null
  muteCommandLevels: MuteLevel[] | null
  community: CommunitySettings | null
}

export interface MediaJob {
  id: string
  connectionId: string
  channelId: string
  sourceUrl: string
  trigger?: string
  status: string
  downloadUrl?: string
  error?: string
  commentError?: string
  commentCount?: number
  commentSent?: boolean
  note?: string
  originalBytes?: number
  deliveredBytes?: number
  deliveryType?: 'VIDEO' | 'FILE' | 'IMAGE'
  createdAt: number | string
}

export interface MediaJobTestRequest {
  connectionId: string
  channelId: string
  sourceUrl: string
}

export interface MediaStorageSettings {
  hostDirectory: string | null
  containerDirectory: string
}

export interface UserOption {
  id: string
  username: string
  nickname: string
  deptNames?: string[]
}

export interface PageResult<T> {
  records: T[]
  total: number
}

export const POLICY_OVERRIDE_FIELDS = [
  'enabled',
  'mediaEnabled',
  'mediaProviderEndpoint',
  'joinVerificationEnabled',
  'websiteApprovalRequired',
  'aiMentionOnly',
  'approvedAnswers',
  'rejectedAnswers',
  'aiFallbackEnabled',
  'failClosed',
  'providerCode',
  'modelCode',
  'riskMonitorEnabled',
  'riskBatchSize',
  'riskAlertConfidence',
  'riskAlertGroup',
  'riskAlertAdmin',
  'riskAlertAdminUserIds',
  'riskAlertGroupChannelId',
  'riskMuteEnabled',
  'riskMuteLowConfidence',
  'riskMuteLowSeconds',
  'riskMuteHighConfidence',
  'riskMuteHighSeconds',
  'muteCommandEnabled',
  'muteCommandLevels',
  'community',
] as const

export type PolicyOverrideField = (typeof POLICY_OVERRIDE_FIELDS)[number]

export function emptyPolicy(connectionId = '', channelId = ''): AutomationPolicy {
  return {
    connectionId,
    channelId,
    enabled: true,
    mediaEnabled: false,
    mediaProviderEndpoint: '',
    joinVerificationEnabled: false,
    websiteApprovalRequired: false,
    aiMentionOnly: true,
    approvedAnswers: [],
    rejectedAnswers: [],
    aiFallbackEnabled: false,
    failClosed: true,
    providerCode: '',
    modelCode: '',
    riskMonitorEnabled: false,
    riskBatchSize: 20,
    riskAlertConfidence: 80,
    riskAlertGroup: false,
    riskAlertAdmin: false,
    riskAlertAdminUserIds: [],
    riskAlertGroupChannelId: '',
    riskMuteEnabled: false,
    riskMuteLowConfidence: 70,
    riskMuteLowSeconds: 600,
    riskMuteHighConfidence: 90,
    riskMuteHighSeconds: 86400,
    muteCommandEnabled: false,
    muteCommandLevels: defaultMuteLevels(),
    community: defaultCommunitySettings(),
  }
}

export function completeOverride(policy: AutomationPolicy): AutomationPolicyOverride {
  return {
    ...policy,
    approvedAnswers: [...policy.approvedAnswers],
    rejectedAnswers: [...policy.rejectedAnswers],
    riskAlertAdminUserIds: [...policy.riskAlertAdminUserIds],
    riskAlertGroupChannelId: policy.riskAlertGroupChannelId ?? '',
    muteCommandEnabled: policy.muteCommandEnabled ?? false,
    muteCommandLevels: (policy.muteCommandLevels ?? defaultMuteLevels()).map(level => ({ ...level })),
    community: { ...(policy.community ?? defaultCommunitySettings()) },
  }
}

export function emptyOverride(connectionId = '', channelId = ''): AutomationPolicyOverride {
  return {
    connectionId,
    channelId,
    enabled: null,
    mediaEnabled: null,
    mediaProviderEndpoint: null,
    joinVerificationEnabled: null,
    websiteApprovalRequired: null,
    aiMentionOnly: null,
    approvedAnswers: null,
    rejectedAnswers: null,
    aiFallbackEnabled: null,
    failClosed: null,
    providerCode: null,
    modelCode: null,
    riskMonitorEnabled: null,
    riskBatchSize: null,
    riskAlertConfidence: null,
    riskAlertGroup: null,
    riskAlertAdmin: null,
    riskAlertAdminUserIds: null,
    riskAlertGroupChannelId: null,
    riskMuteEnabled: null,
    riskMuteLowConfidence: null,
    riskMuteLowSeconds: null,
    riskMuteHighConfidence: null,
    riskMuteHighSeconds: null,
    muteCommandEnabled: null,
    muteCommandLevels: null,
    community: null,
  }
}

export function policyFromOverride(override: AutomationPolicyOverride): AutomationPolicy {
  return {
    connectionId: override.connectionId,
    channelId: override.channelId,
    enabled: override.enabled ?? true,
    mediaEnabled: override.mediaEnabled ?? false,
    mediaProviderEndpoint: override.mediaProviderEndpoint ?? '',
    joinVerificationEnabled: override.joinVerificationEnabled ?? false,
    websiteApprovalRequired: override.websiteApprovalRequired ?? false,
    aiMentionOnly: override.aiMentionOnly ?? true,
    approvedAnswers: override.approvedAnswers ?? [],
    rejectedAnswers: override.rejectedAnswers ?? [],
    aiFallbackEnabled: override.aiFallbackEnabled ?? false,
    failClosed: override.failClosed ?? true,
    providerCode: override.providerCode ?? '',
    modelCode: override.modelCode ?? '',
    riskMonitorEnabled: override.riskMonitorEnabled ?? false,
    riskBatchSize: override.riskBatchSize ?? 20,
    riskAlertConfidence: override.riskAlertConfidence ?? 80,
    riskAlertGroup: override.riskAlertGroup ?? false,
    riskAlertAdmin: override.riskAlertAdmin ?? false,
    riskAlertAdminUserIds: override.riskAlertAdminUserIds ?? [],
    riskAlertGroupChannelId: override.riskAlertGroupChannelId ?? '',
    riskMuteEnabled: override.riskMuteEnabled ?? false,
    riskMuteLowConfidence: override.riskMuteLowConfidence ?? 70,
    riskMuteLowSeconds: override.riskMuteLowSeconds ?? 600,
    riskMuteHighConfidence: override.riskMuteHighConfidence ?? 90,
    riskMuteHighSeconds: override.riskMuteHighSeconds ?? 86400,
    muteCommandEnabled: override.muteCommandEnabled ?? false,
    muteCommandLevels: override.muteCommandLevels ?? defaultMuteLevels(),
    community: override.community ?? defaultCommunitySettings(),
  }
}

export type MediaPlatform = 'bilibili' | 'douyin'
export interface MediaPlatformSession {
  platform: MediaPlatform
  status: 'UNCONFIGURED' | 'EMPTY' | 'EXPIRED' | 'PENDING' | 'SAVED'
  message: string
  expiresAt: number | string
  screenshotUrl?: string
}

export interface CommunitySettings {
  reportsEnabled: boolean
  searchEnabled: boolean
  retentionDays: number
  reportCooldownSeconds: number
  warningMuteThreshold: number
  warningMuteSeconds: number
  warningKickThreshold: number
}
export function defaultCommunitySettings(): CommunitySettings {
  return { reportsEnabled: false, searchEnabled: false, retentionDays: 7, reportCooldownSeconds: 60, warningMuteThreshold: 0, warningMuteSeconds: 600, warningKickThreshold: 0 }
}
export interface ArchivedMessage {
  id: string
  connectionId: string
  channelId: string
  messageId: string
  senderId: string
  senderName: string
  content: string
  mentions: string[]
  replyMessageId: string
  receivedAt: string | number
  category?: 'text' | 'image' | 'link' | 'other'
  recalled?: boolean
  recalledAt?: string | number
  recalledBy?: string
}
export interface ArchivedMember {
  id: string
  name: string
  messageCount: number
  lastSeenAt: string | number
  recalledCount: number
}
export interface CommunityReport {
  id: string
  connectionId: string
  channelId: string
  messageId: string
  targetId: string
  targetName: string
  sourceContent: string
  sourceReceivedAt: string | number
  status: 'PENDING' | 'CONFIRMED' | 'DISMISSED' | 'REVOKED'
  reporterCount: number
  reporters: { userId: string, name: string, reason: string, at: string | number }[]
  createdAt: string | number
  history: { action: string, operatorId: string, note: string, at: string | number }[]
  notification: { status: string, deliveries: { recipient: string, success: boolean, message: string }[] }
  action: { status: string, kind?: string, seconds?: string | number, message: string }
}
export interface CommunityQuery { connectionId: string, channelId: string, page?: number, size?: number, keyword?: string, senderId?: string, mentionedUserId?: string, status?: string, messageId?: string, category?: string, recalled?: string }
export interface CommunityReview { connectionId: string, channelId: string, id: string, action: 'CONFIRM' | 'DISMISS' | 'REVOKE', note: string }
