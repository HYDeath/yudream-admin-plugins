import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AiProviderOption, ModelPolicy, Option } from '../types'

export interface LifeStateSettings {
  connectionId: string
  channelId: string
  enabled: boolean
  timezone: string
  historyReferenceDays: number
  extraRequirements: string
  models: ModelPolicy
}
export interface LifeStateSlot {
  time: string
  startMinute: number
  endMinute: number
  explicit: boolean
  schedule: string
  outfit: string
  mood: string
  location: string
  note: string
}
export interface LifeStateDay {
  id: string
  groupKey: string
  scopeKey: string
  date: string
  timezone: string
  scheduleSummary: string
  styleSummary: string
  timeline: LifeStateSlot[]
  generatedAt: number
}
export interface LifeStateStatus {
  enabled: boolean
  running: boolean
  phase: 'DISABLED' | 'RUNNING' | 'FAILED' | 'READY' | 'EXHAUSTED' | 'WAITING'
  date: string
  timezone: string
  currentTime: string
  automaticAttempts: number
  maxAutomaticAttempts: number
  nextAttemptAt: number
  error: string
  state: LifeStateDay | null
  current: LifeStateSlot | null
}

const base = '/admin/life-state'
const scope = (connectionId: string, channelId: string) => new URLSearchParams({ connectionId, channelId })
export function createLifeStateApi(sdk: YuDreamPluginSdk) {
  return {
    connections: () => sdk.http.get<Option[]>(`${base}/options/connections`),
    groups: (connectionId: string) => sdk.http.get<Option[]>(`${base}/options/groups?` + new URLSearchParams({ connectionId })),
    providers: () => sdk.http.get<AiProviderOption[]>(`${base}/options/providers`),
    settings: (connectionId: string, channelId: string) => sdk.http.get<LifeStateSettings>(`${base}/settings?` + scope(connectionId, channelId)),
    saveSettings: (settings: LifeStateSettings) => sdk.http.request<LifeStateSettings>(`${base}/settings`, { method: 'PUT', data: settings }),
    status: (connectionId: string, channelId: string) => sdk.http.get<LifeStateStatus>(`${base}/status?` + scope(connectionId, channelId)),
    day: (connectionId: string, channelId: string, date: string) => sdk.http.get<LifeStateDay | null>(`${base}/day?` + new URLSearchParams({ connectionId, channelId, date })),
    generate: (connectionId: string, channelId: string, requirements: string) => sdk.http.post<LifeStateStatus>(`${base}/generate`, { connectionId, channelId, requirements }),
  }
}
