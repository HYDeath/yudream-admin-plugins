import type { YuDreamPluginAiClient, YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { DecisionProviderOption, MediaSettings, Sticker, StickerFilters, StickerPage, StickerUpload, ActivityEventPage, ActivityFilters, ActivityHeatmapCell, ActivityOverview, ActivityTimelinePoint, ActivityUserSummary, GroupPolicy, MemoryProfile, MemoryProfilePage, MemoryProfileUpdate, Option, ProfileObservation, ProfileAnalysisStatus } from '../types'

function query(filters: ActivityFilters) {
  const values = new URLSearchParams()
  if (filters.from != null) values.set('from', String(filters.from))
  if (filters.to != null) values.set('to', String(filters.to))
  if (filters.connectionId) values.set('connectionId', filters.connectionId)
  if (filters.channelId) values.set('channelId', filters.channelId)
  if (filters.type) values.set('type', filters.type)
  if (filters.user) values.set('user', filters.user)
  if (filters.bucket) values.set('bucket', filters.bucket)
  if (filters.timezone) values.set('timezone', filters.timezone)
  const text = values.toString()
  return text ? `?${text}` : ''
}

type MessagingCatalog = {
  connections: () => Promise<Option[]>
  groups: (connectionId: string) => Promise<Option[]>
}

function messagingCatalog(sdk: YuDreamPluginSdk): MessagingCatalog {
  const client = (sdk as YuDreamPluginSdk & { messaging?: MessagingCatalog }).messaging
  if (!client) {
    return {
      connections: async () => [],
      groups: async () => [],
    }
  }
  return client
}

function aiCatalog(sdk: YuDreamPluginSdk): Pick<YuDreamPluginAiClient, 'agents' | 'providers'> {
  const client = sdk.ai
  if (!client) {
    const unavailable = async (): Promise<never> => { throw new Error('当前宿主未提供系统 AI 目录，请升级宿主后重新加载') }
    return {
      agents: unavailable,
      providers: unavailable,
    }
  }
  return client
}

export function createAiChatbotApi(sdk: YuDreamPluginSdk) {
  const messaging = messagingCatalog(sdk)
  const ai = aiCatalog(sdk)
  return {
    mediaSettings: () => sdk.http.get<MediaSettings>('/admin/media-settings'),
    saveMediaSettings: (settings: MediaSettings) => sdk.http.request<MediaSettings>('/admin/media-settings', { method: 'PUT', data: { settings } }),
    stickers: (filters: StickerFilters, page: number, size: number) => sdk.http.get<StickerPage>('/admin/stickers?' + new URLSearchParams({ ...filters, page: String(page), size: String(size) })),
    stickerContent: (id: string) => sdk.http.blob('/admin/sticker/content?id=' + encodeURIComponent(id)),
    stickerThumbnail: (id: string) => sdk.http.blob('/admin/sticker/thumbnail?id=' + encodeURIComponent(id)),
    uploadSticker: (file: File, form: StickerUpload) => {
      const data = new FormData()
      data.append('file', file)
      for (const [key, value] of Object.entries(form)) data.append(key, Array.isArray(value) ? value.join(',') : String(value))
      return sdk.http.request<Sticker>('/admin/stickers/upload', { method: 'POST', data })
    },
    updateSticker: (sticker: Pick<Sticker, 'id' | 'name' | 'description' | 'tags' | 'enabled'>) => sdk.http.request<Sticker>('/admin/sticker', { method: 'PUT', data: sticker }),
    deleteSticker: (id: string) => sdk.http.request('/admin/sticker?id=' + encodeURIComponent(id), { method: 'DELETE' }),
    policies: () => sdk.http.get<GroupPolicy[]>('/admin/policies'),
    policy: (connectionId: string, channelId: string) => sdk.http.get<GroupPolicy>(`/admin/policy?connectionId=${encodeURIComponent(connectionId)}&channelId=${encodeURIComponent(channelId)}`),
    save: (policy: GroupPolicy) => sdk.http.request<GroupPolicy>('/admin/policy', { method: 'PUT', data: policy }),
    saveBatch: (connectionIds: string[], channelIds: string[], policy: GroupPolicy) => sdk.http.request<GroupPolicy[]>('/admin/policies/batch', { method: 'PUT', data: { connectionIds, channelIds, policy } }),
    connections: () => messaging.connections(),
    groups: (connectionId: string) => connectionId ? messaging.groups(connectionId) : Promise.resolve([]),
    agents: () => ai.agents(),
    aiProviders: () => ai.providers(),
    decisionProviders: () => sdk.http.get<DecisionProviderOption[]>('/admin/options/decision-providers'),
    memoryProfiles: (page: number, size: number) => sdk.http.get<MemoryProfilePage>(`/admin/memory-profiles?page=${page}&size=${size}`),
    memoryProfile: (id: string) => sdk.http.get<MemoryProfile>('/admin/memory-profile?id=' + encodeURIComponent(id)),
    saveMemoryProfile: (profile: MemoryProfileUpdate) => sdk.http.request<MemoryProfile>('/admin/memory-profile', { method: 'PUT', data: profile }),
    setMemoryProfileEnabled: (id: string, enabled: boolean) => sdk.http.request<MemoryProfile>(`/admin/memory-profile/enabled?id=${encodeURIComponent(id)}&enabled=${enabled}`, { method: 'POST' }),
    deleteMemoryProfile: (id: string) => sdk.http.request('/admin/memory-profile?id=' + encodeURIComponent(id), { method: 'DELETE' }),
    analyzeMemoryProfile: (id: string) => sdk.http.post<MemoryProfile>(`/admin/memory-profile/analyze?id=${encodeURIComponent(id)}`),
    analyzeAllMemoryProfiles: () => sdk.http.post<{ total: number; analyzed: number; skipped: number; failed: number; failures: string[] }>('/admin/memory-profiles/analyze-all'),
    profileAnalysisStatus: (id: string) => sdk.http.get<ProfileAnalysisStatus>('/admin/memory-profile/analysis-status?id=' + encodeURIComponent(id)),
    profileObservations: (id: string) => sdk.http.get<ProfileObservation[]>(`/admin/memory-profile/observations?id=${encodeURIComponent(id)}`),
    activityOverview: (filters: ActivityFilters) => sdk.http.get<ActivityOverview>('/admin/statistics/overview' + query(filters)),
    activityTimeline: (filters: ActivityFilters) => sdk.http.get<ActivityTimelinePoint[]>('/admin/statistics/timeline' + query(filters)),
    activityHeatmap: (filters: ActivityFilters) => sdk.http.get<ActivityHeatmapCell[]>('/admin/statistics/heatmap' + query(filters)),
    activityUsers: (filters: ActivityFilters) => sdk.http.get<ActivityUserSummary[]>('/admin/statistics/users' + query(filters)),
    activityEvents: (filters: ActivityFilters, page: number, size: number) => sdk.http.get<ActivityEventPage>(`/admin/statistics/events${query(filters)}${query(filters) ? '&' : '?'}page=${page}&size=${size}`),
  }
}
