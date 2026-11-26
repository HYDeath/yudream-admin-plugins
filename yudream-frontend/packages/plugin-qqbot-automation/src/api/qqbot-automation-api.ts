import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type {
  AiProviderOption,
  ArchivedMember, ArchivedMessage, CommunityReport, CommunityQuery, CommunityReview,
  GroupDiagnostics,
  AutomationPolicy,
  AutomationPolicyOverride,
  MediaJob,
  MediaPlatform,
  MediaPlatformSession,
  MediaJobTestRequest,
  MediaStorageSettings,
  Option,
  PageResult,
  UserOption,
} from '../types'

type MessagingCatalog = {
  connections: () => Promise<Option[]>
  groups: (connectionId: string) => Promise<Option[]>
}

type AiCatalog = {
  providers: () => Promise<AiProviderOption[]>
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

function aiCatalog(sdk: YuDreamPluginSdk): AiCatalog {
  const client = (sdk as YuDreamPluginSdk & { ai?: AiCatalog }).ai
  if (!client) {
    return { providers: async () => [] }
  }
  return client
}

export function createQqbotAutomationApi(sdk: YuDreamPluginSdk) {
  const messaging = messagingCatalog(sdk)
  const ai = aiCatalog(sdk)
  const query = (value: CommunityQuery) => new URLSearchParams(Object.entries(value).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => [k, String(v)])).toString()
  return {
    communityReports: (value: CommunityQuery) => sdk.http.get<PageResult<CommunityReport>>('/admin/community/reports?' + query(value)),
    communityReport: (connectionId: string, channelId: string, id: string) => sdk.http.get<CommunityReport>('/admin/community/report?' + query({ connectionId, channelId }) + '&id=' + encodeURIComponent(id)),
    reviewReport: (value: CommunityReview) => sdk.http.request<CommunityReport>('/admin/community/review', { method: 'POST', data: value }),
    communityMessages: (value: CommunityQuery) => sdk.http.get<PageResult<ArchivedMessage>>('/admin/community/messages?' + query(value)),
    communityParticipants: (connectionId: string, channelId: string) => sdk.http.get<ArchivedMember[]>('/admin/community/participants?' + query({ connectionId, channelId })),
    defaultPolicy: (connectionId: string) => sdk.http.get<AutomationPolicy>(`/admin/default-policy?connectionId=${encodeURIComponent(connectionId)}`),
    saveDefaultPolicy: (policy: AutomationPolicy) => sdk.http.request<AutomationPolicy>('/admin/default-policy', { method: 'PUT', data: policy }),
    groupOverrides: (connectionId: string, page: number, size: number) => sdk.http.get<PageResult<AutomationPolicyOverride>>(`/admin/group-overrides?connectionId=${encodeURIComponent(connectionId)}&page=${page}&size=${size}`),
    groupOverride: (connectionId: string, channelId: string) => sdk.http.get<AutomationPolicyOverride | null>(`/admin/group-overrides/${encodeURIComponent(channelId)}?connectionId=${encodeURIComponent(connectionId)}`),
    saveGroupOverride: (override: AutomationPolicyOverride) => sdk.http.request<AutomationPolicyOverride>('/admin/group-overrides', { method: 'PUT', data: override }),
    deleteGroupOverride: (connectionId: string, channelId: string) => sdk.http.request<{ deleted: boolean }>(`/admin/group-overrides/${encodeURIComponent(channelId)}?connectionId=${encodeURIComponent(connectionId)}`, { method: 'DELETE' }),
    groupDiagnostics: (connectionId: string, channelId: string) => sdk.http.get<GroupDiagnostics>(`/admin/group-diagnostics?connectionId=${encodeURIComponent(connectionId)}&channelId=${encodeURIComponent(channelId)}`),
    connections: () => messaging.connections(),
    groups: (connectionId: string) => connectionId
      ? sdk.http.get<Option[]>(`/admin/options/groups?connectionId=${encodeURIComponent(connectionId)}`)
      : Promise.resolve([]),
    saveGroupAlias: (request: { connectionId: string, channelId: string, alias: string }) =>
      sdk.http.request<Option>('/admin/group-aliases', { method: 'PUT', data: request }),
    identifyGroup: (request: { connectionId: string, channelId: string }) =>
      sdk.http.request<{ sent: boolean, channelId: string }>('/admin/group-aliases/identify', { method: 'POST', data: request }),
    aiOptions: () => ai.providers(),
    mediaJob: (id: string) => sdk.http.get<MediaJob | null>(`/admin/media-jobs/${encodeURIComponent(id)}`),
    mediaJobs: (page: number, size: number) => sdk.http.get<PageResult<MediaJob>>(`/admin/media-jobs?page=${page}&size=${size}`),
    clearMediaJobs: () => sdk.http.request<{ deleted: number }>('/admin/media-jobs', { method: 'DELETE' }),
    startMediaTest: (request: MediaJobTestRequest) => sdk.http.request<{ id: string; trigger: string }>('/admin/media-jobs/test', { method: 'POST', data: request }),
    platformSession: (platform: MediaPlatform, operation: 'status' | 'start' | 'cancel' | 'clear' = 'status') =>
      sdk.http.request<MediaPlatformSession>(`/admin/platform-sessions/${platform}/${operation}`, { method: 'POST' }),
    mediaSettings: () => sdk.http.get<MediaStorageSettings>('/admin/media-settings'),
    saveMediaSettings: (settings: MediaStorageSettings) => sdk.http.request<MediaStorageSettings>('/admin/media-settings', { method: 'PUT', data: settings }),
    userOptions: (keyword: string, page: number, size: number) => sdk.http.get<PageResult<UserOption>>(`/admin/options/users?keyword=${encodeURIComponent(keyword)}&page=${page}&size=${size}`),
  }
}
