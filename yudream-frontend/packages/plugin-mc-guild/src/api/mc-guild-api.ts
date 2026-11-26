import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type {
  AdminBindingView,
  AdminOverview,
  GuildDetail,
  GuildSettingsView,
  GuildSummary,
  MyProfile,
  OptionsView,
  PageResult,
  RankingEntry,
  SiteMeta,
  SyncResult,
} from '../types'

function query(params: Record<string, unknown>): string {
  const qs = Object.entries(params)
    .filter(([, value]) => value !== undefined && value !== null && value !== '')
    .map(([key, value]) => `${key}=${encodeURIComponent(String(value))}`)
    .join('&')
  return qs ? `?${qs}` : ''
}

/**
 * LOGO 上传用 FormData：宿主 axios 封装对 FormData 会跳过 JSON 加密与 Content-Type 覆写，
 * 直接把 multipart 交给容器解析，插件端点通过 request.parts() 读取。
 */
function logoForm(file: File, guildId?: string): FormData {
  const form = new FormData()
  form.append('file', file)
  if (guildId) {
    form.append('guildId', guildId)
  }
  return form
}

export function createMcGuildApi(sdk: YuDreamPluginSdk) {
  return {
    publicApi: {
      meta: (): Promise<SiteMeta> => sdk.http.get<SiteMeta>('/public/meta'),
      options: (): Promise<OptionsView> => sdk.http.get<OptionsView>('/public/options'),
      guilds: (params: { keyword?: string, sort?: string, page?: number, size?: number }): Promise<PageResult<GuildSummary>> =>
        sdk.http.get<PageResult<GuildSummary>>(`/public/guilds${query(params)}`),
      rankings: (params: { sort?: string, limit?: number }): Promise<{ records: RankingEntry[] }> =>
        sdk.http.get<{ records: RankingEntry[] }>(`/public/rankings${query(params)}`),
      guild: (guildId: string): Promise<GuildDetail> =>
        sdk.http.get<GuildDetail>(`/public/guilds/${encodeURIComponent(guildId)}`),
    },
    me: {
      profile: (): Promise<MyProfile> => sdk.http.get<MyProfile>('/me/profile'),
      guild: (guildId: string): Promise<GuildDetail> =>
        sdk.http.get<GuildDetail>(`/me/guilds/${encodeURIComponent(guildId)}`),
      submitBinding: (payload: { playerUuid: string, playerName: string }) =>
        sdk.http.post('/me/binding', payload),
      uploadLogo: (file: File, guildId?: string) =>
        sdk.http.request('/me/logo', { method: 'POST', data: logoForm(file, guildId) }),
    },
    admin: {
      overview: (): Promise<AdminOverview> => sdk.http.get<AdminOverview>('/admin/overview'),
      settings: (): Promise<GuildSettingsView> => sdk.http.get<GuildSettingsView>('/admin/settings'),
      saveSettings: (data: Partial<GuildSettingsView>) =>
        sdk.http.request('/admin/settings', { method: 'PUT', data }),
      pull: (): Promise<SyncResult> => sdk.http.post<SyncResult>('/admin/sync/pull'),
      // 以对象包一层提交：宿主请求层会加密/序列化非 FormData 载荷，直接发裸字符串会被再编码一次
      push: (json: string): Promise<SyncResult> => sdk.http.post<SyncResult>('/admin/sync/push', { json }),
      upload: (file: File): Promise<SyncResult> => {
        const form = new FormData()
        form.append('file', file)
        return sdk.http.request<SyncResult>('/admin/sync/upload', { method: 'POST', data: form })
      },
      guilds: (params: { keyword?: string, sort?: string, page?: number, size?: number }): Promise<PageResult<GuildSummary>> =>
        sdk.http.get<PageResult<GuildSummary>>(`/admin/guilds${query(params)}`),
      uploadGuildLogo: (guildId: string, file: File): Promise<unknown> => {
        const form = new FormData()
        form.append('file', file)
        return sdk.http.request(`/admin/guilds/${encodeURIComponent(guildId)}/logo`, { method: 'POST', data: form })
      },
      deleteGuildLogo: (guildId: string): Promise<unknown> =>
        sdk.http.request(`/admin/guilds/${encodeURIComponent(guildId)}/logo`, { method: 'DELETE' }),
      bindings: (params: { status?: string, page?: number, size?: number }): Promise<PageResult<AdminBindingView>> =>
        sdk.http.get<PageResult<AdminBindingView>>(`/admin/bindings${query(params)}`),
      approve: (userId: string): Promise<unknown> =>
        sdk.http.post(`/admin/bindings/${encodeURIComponent(userId)}/approve`),
      reject: (userId: string): Promise<unknown> =>
        sdk.http.post(`/admin/bindings/${encodeURIComponent(userId)}/reject`),
      bind: (userId: string, playerUuid: string): Promise<unknown> =>
        sdk.http.post(`/admin/bindings/${encodeURIComponent(userId)}/bind`, { playerUuid }),
    },
  }
}

export type McGuildApi = ReturnType<typeof createMcGuildApi>

/** LOGO 走 SDK 的 URL 拼接，避免写死宿主 origin。 */
export function logoAssetUrl(sdk: YuDreamPluginSdk, logoUrl: string): string {
  return logoUrl ? sdk.http.url(`/public/${logoUrl}`) : ''
}

export function formatTime(value: number | null | undefined): string {
  if (!value) {
    return '—'
  }
  const date = new Date(Number(value))
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function formatNumber(value: number | null | undefined): string {
  return typeof value === 'number' ? value.toLocaleString('zh-CN') : '—'
}

export function formatBytes(value: number): string {
  if (!value) {
    return '—'
  }
  if (value >= 1024 * 1024) {
    return `${(value / 1024 / 1024).toFixed(1)} MB`
  }
  return `${Math.round(value / 1024)} KB`
}
