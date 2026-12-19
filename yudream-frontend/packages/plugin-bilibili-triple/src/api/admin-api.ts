import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Binding, UidEntry, SettingSchema, TripleMeta, VideoInfo } from '../types'
export function createAdminApi(sdk: YuDreamPluginSdk) {
  const { http } = sdk
  return {
    schema: () => http.get<SettingSchema>('/admin/settings/schema'),
    settings: () => http.get<{ values: TripleMeta, upstream: { blockedUntil?: string, strikes?: number } }>('/admin/settings'),
    save: (data: TripleMeta) => {
      const { configured: _configured, ...values } = data
      return http.request('/admin/settings', { method: 'PUT', data: values })
    },
    videos: () => http.get<{ videos: VideoInfo[] }>('/admin/videos'),
    saveVideo: (data: Pick<VideoInfo, 'bvid' | 'title' | 'owner' | 'cover'>) => http.request<{ videos: VideoInfo[] }>('/admin/videos', { method: 'PUT', data }),
    bindings: (page: number, size: number, keyword: string) => http.get<{ records: Binding[], total: string }>(`/admin/bindings?${new URLSearchParams({ page: String(page), size: String(size), keyword })}`),
    uids: (page: number, size: number, keyword: string, conflicts: boolean) => http.get<{ records: UidEntry[], total: string, conflicts: string }>(`/admin/uids?${new URLSearchParams({ page: String(page), size: String(size), keyword, conflicts: String(conflicts) })}`),
    release: (mid: string, userId: string, reason: string) => http.post(`/admin/uids/${encodeURIComponent(mid)}/release`, { userId, reason }),
    unbind: (userId: string, reason: string) => http.post(`/admin/bindings/${encodeURIComponent(userId)}/unbind`, { reason }),
  }
}
