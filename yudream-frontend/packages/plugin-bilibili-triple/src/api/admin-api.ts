import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Binding, SettingSchema, TripleMeta } from '../types'
export function createAdminApi(sdk: YuDreamPluginSdk) {
  const { http } = sdk
  return {
    schema: () => http.get<SettingSchema>('/admin/settings/schema'),
    settings: () => http.get<{ values: TripleMeta, upstream: { blockedUntil?: string, strikes?: number } }>('/admin/settings'),
    save: (data: TripleMeta) => {
      const { configured: _configured, ...values } = data
      return http.request('/admin/settings', { method: 'PUT', data: values })
    },
    bindings: (page: number, size: number, keyword: string) => http.get<{ records: Binding[], total: string }>(`/admin/bindings?${new URLSearchParams({ page: String(page), size: String(size), keyword })}`),
    unbind: (userId: string, reason: string) => http.post(`/admin/bindings/${encodeURIComponent(userId)}/unbind`, { reason }),
  }
}
