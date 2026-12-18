import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type {
  BindSettings,
  GroupLeaveRecord,
  LinkGuard,
  UnionProbe,
  BotConnectionState,
  BridgeState,
  ConnectionOption,
  QqRobotNotice,
  QqBotSettings,
  QqIntegrationSettings,
  QqBotTestResult,
  GroupSettings,
  ScheduledMessage,
  ImageTemplateDetail,
  ImageTemplateSummary,
  CommandSettings,
  CommandTestResult,
  BindingRecord,
  PageResult,
  PendingCode,
  RenderStatus,
  ResourceCard,
} from '../types'

export function createQqRobotApi(sdk: YuDreamPluginSdk) {
  return {
    bindSettings: () => sdk.http.get<BindSettings>('/admin/settings/bind'),
    saveBindSettings: (settings: BindSettings) =>
      sdk.http.request<BindSettings>('/admin/settings/bind', { method: 'PUT', data: settings }),

    groupLeaves: () => sdk.http.get<{ records: GroupLeaveRecord[] }>('/admin/group-leaves'),

    linkGuard: () => sdk.http.get<LinkGuard>('/admin/link-guard'),
    resetLinkGuard: () => sdk.http.request<LinkGuard>('/admin/link-guard/reset', { method: 'POST', data: {} }),
    unionProbe: () => sdk.http.get<UnionProbe>('/admin/union-probe'),
    saveUnionProbe: (data: { enabled: boolean, clear?: boolean }) =>
      sdk.http.request<UnionProbe>('/admin/union-probe', { method: 'PUT', data }),

    commandSettings: () => sdk.http.get<CommandSettings>('/admin/settings/commands'),
    saveCommandSettings: (settings: CommandSettings) =>
      sdk.http.request<CommandSettings>('/admin/settings/commands', { method: 'PUT', data: settings }),
    testCommand: (text: string, scope: string, commands?: CommandSettings) =>
      sdk.http.request<CommandTestResult>('/admin/settings/commands/test',
        { method: 'POST', data: { text, scope, commands } }),

    integrationSettings: () => sdk.http.get<QqIntegrationSettings>('/admin/settings/integrations'),
    saveIntegrationSettings: (settings: QqIntegrationSettings) =>
      sdk.http.request<QqIntegrationSettings>('/admin/settings/integrations', { method: 'PUT', data: settings }),

    botSettings: () => sdk.http.get<QqBotSettings>('/admin/settings/bot'),
    saveBotSettings: (settings: QqBotSettings & { appSecret?: string, webhookPublicKey?: string }) =>
      sdk.http.request<QqBotSettings>('/admin/settings/bot', { method: 'PUT', data: settings }),
    testBot: () => sdk.http.request<QqBotTestResult>('/admin/settings/bot/test', { method: 'POST', data: {} }),
    botConnections: () => sdk.http.get<BotConnectionState>('/admin/settings/bot/connections'),

    servers: () => sdk.http.get<{ available: boolean, servers: { id: string, name: string, online: string, edition: string }[] }>(
      '/admin/servers'),

    groups: (page: number, size: number) =>
      sdk.http.get<PageResult<GroupSettings>>(`/admin/groups?page=${page}&size=${size}`),
    saveGroup: (group: GroupSettings) =>
      sdk.http.request<GroupSettings>('/admin/groups', { method: 'PUT', data: group }),
    deleteGroup: (groupId: string) =>
      sdk.http.request<{ deleted: boolean }>(`/admin/groups/${encodeURIComponent(groupId)}`, { method: 'DELETE' }),

    schedules: () => sdk.http.get<{ records: ScheduledMessage[] }>('/admin/schedules'),
    saveSchedule: (task: ScheduledMessage) =>
      sdk.http.request<ScheduledMessage>('/admin/schedules', { method: 'PUT', data: task }),
    deleteSchedule: (id: string) =>
      sdk.http.request<{ deleted: boolean }>(`/admin/schedules/${encodeURIComponent(id)}`, { method: 'DELETE' }),
    runSchedule: (id: string) =>
      sdk.http.request<{ delivered: boolean }>(`/admin/schedules/${encodeURIComponent(id)}/run`, { method: 'POST', data: {} }),

    connections: () => sdk.http.get<ConnectionOption[]>('/admin/connections'),
    availableGroups: (connectionId: string) =>
      sdk.http.get<{ id: string, name: string }[]>(`/admin/options/groups?connectionId=${encodeURIComponent(connectionId)}`),

    bindings: (page: number, size: number, keyword = '', needsVerification = false, serverId = '') =>
      sdk.http.get<PageResult<BindingRecord>>(
        `/admin/bindings?page=${page}&size=${size}&keyword=${encodeURIComponent(keyword)}&needsVerification=${needsVerification}&serverId=${encodeURIComponent(serverId)}`),
    deleteBinding: (socialId: string, player: string) =>
      sdk.http.request<{ deleted: boolean }>(
        `/admin/bindings/${encodeURIComponent(socialId)}/${encodeURIComponent(player)}`, { method: 'DELETE' }),
    issueBindingCode: (player: string, serverId = '') =>
      sdk.http.request<PendingCode>(
        `/admin/binding-codes?player=${encodeURIComponent(player)}&serverId=${encodeURIComponent(serverId)}`,
        { method: 'POST', data: {} }),

    cards: (page: number, size: number, keyword = '') =>
      sdk.http.get<PageResult<ResourceCard>>(`/resources?page=${page}&size=${size}&keyword=${encodeURIComponent(keyword)}`),
    saveCard: (card: Partial<ResourceCard>) =>
      sdk.http.request<ResourceCard>('/admin/resources', { method: 'PUT', data: card }),
    deleteCard: (id: string) =>
      sdk.http.request<{ deleted: boolean }>(`/admin/resources/${encodeURIComponent(id)}`, { method: 'DELETE' }),
    refreshCard: (id: string) =>
      sdk.http.request<{ refreshed: boolean }>(`/admin/resources/${encodeURIComponent(id)}/refresh`, { method: 'POST' }),

    bridge: () => sdk.http.get<BridgeState>('/admin/bridge'),
    rotateToken: (serverId: string, name: string) =>
      sdk.http.request<{ id: string, name: string, token: string }>('/admin/bridge/rotate-token',
        { method: 'POST', data: { serverId, name } }),
    kick: (serverId: string, player: string, message: string) =>
      sdk.http.request<{ sent: boolean }>('/admin/bridge/kick', { method: 'POST', data: { serverId, player, message } }),

    renderStatus: () => sdk.http.get<RenderStatus>('/admin/render/status'),
    notices: () => sdk.http.get<{ notices: QqRobotNotice[] }>('/notices'),

    templates: (keyword = '', category = '') =>
      sdk.http.get<{ records: ImageTemplateSummary[] }>(
        `/admin/templates?keyword=${encodeURIComponent(keyword)}&category=${encodeURIComponent(category)}`),
    template: (id: string) =>
      sdk.http.get<ImageTemplateDetail>(`/admin/templates/${encodeURIComponent(id)}`),
    saveTemplate: (template: Partial<ImageTemplateDetail>) =>
      sdk.http.request<ImageTemplateDetail>('/admin/templates', { method: 'PUT', data: template }),
    deleteTemplate: (id: string) =>
      sdk.http.request<{ deleted: boolean }>(`/admin/templates/${encodeURIComponent(id)}`, { method: 'DELETE' }),
    uploadTemplateCover: async (id: string, file: File) => {
      const form = new FormData()
      form.append('file', file)
      const data = await sdk.http.request<{ cover: string }>(
        `/admin/templates/${encodeURIComponent(id)}/cover`, { method: 'POST', data: form })
      return data.cover
    },
  }
}

export type QqRobotApi = ReturnType<typeof createQqRobotApi>
