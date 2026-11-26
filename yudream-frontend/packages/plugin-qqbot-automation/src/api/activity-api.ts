import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { ActivityMemberOption, ActivityMembersPage, ActivityPolicy, ActivityPolicyView, ActivityRun } from '../activity-types'
import type { Option, PageResult } from '../types'

function query(connectionId: string, channelId = '', values: Record<string, string | number> = {}) {
  const params = new URLSearchParams({ connectionId, channelId })
  Object.entries(values).forEach(([key, value]) => params.set(key, String(value)))
  return params.toString()
}

export function createActivityApi(sdk: YuDreamPluginSdk) {
  const prefix = '/admin/activity'
  return {
    connections: () => sdk.http.get<Option[]>(`${prefix}/connections`),
    groups: (connectionId: string) => sdk.http.get<Option[]>(`${prefix}/groups?${query(connectionId)}`),
    policy: (connectionId: string, channelId: string) => sdk.http.get<ActivityPolicyView>(`${prefix}/policy?${query(connectionId, channelId)}`),
    savePolicy: (policy: ActivityPolicy) => sdk.http.request<ActivityPolicy>(`${prefix}/policy`, { method: 'PUT', data: policy }),
    inherit: (connectionId: string, channelId: string) => sdk.http.request<ActivityPolicyView>(`${prefix}/policy?${query(connectionId, channelId)}`, { method: 'DELETE' }),
    members: (connectionId: string, channelId: string, page: number, size: number, keyword = '', status = '') =>
      sdk.http.get<ActivityMembersPage>(`${prefix}/members?${query(connectionId, channelId, { page, size, keyword, status })}`),
    memberOptions: (connectionId: string, channelId: string, page: number, size: number, keyword: string) =>
      sdk.http.get<PageResult<ActivityMemberOption>>(`${prefix}/member-options?${query(connectionId, channelId, { page, size, keyword })}`),
    sync: (connectionId: string, channelId: string) => sdk.http.request<{ syncedAt: string }>(`${prefix}/sync`, { method: 'POST', data: { connectionId, channelId } }),
    alias: (connectionId: string, channelId: string, userId: string, alias: string) =>
      sdk.http.request<{ saved: boolean }>(`${prefix}/members/alias`, { method: 'PUT', data: { connectionId, channelId, userId, alias } }),
    clear: (connectionId: string, channelId: string) => sdk.http.request<{ deleted: number }>(`${prefix}/members?${query(connectionId, channelId)}`, { method: 'DELETE' }),
    runs: (connectionId: string, channelId: string, page: number, size: number) =>
      sdk.http.get<PageResult<ActivityRun>>(`${prefix}/runs?${query(connectionId, channelId, { page, size })}`),
    broadcast: (connectionId: string, channelId: string) => sdk.http.request<ActivityRun>(`${prefix}/broadcast`, { method: 'POST', data: { connectionId, channelId } }),
    reset: (connectionId: string, channelId: string) => sdk.http.request<{ reset: boolean }>(`${prefix}/reset`, { method: 'POST', data: { connectionId, channelId } }),
  }
}

export function activityPermission(sdk: YuDreamPluginSdk, action: 'edit' | 'purge' | 'send') {
  const code = `plugin:qqbot-automation:${action}`
  return sdk.account.permissions.some(rule => rule === '*' || rule === '*:*:*' || rule === code)
}
