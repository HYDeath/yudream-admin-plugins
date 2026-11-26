import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { GameResult, GroupSettings, Option, Settings } from '../types'

export function createGameAssistantApi(sdk: YuDreamPluginSdk) {
  return {
    steam: (game: string, mode: string, country: string) => sdk.http.get<GameResult>('/query/steam?' + new URLSearchParams({ game, mode, country })),
    epic: (country: string) => sdk.http.get<GameResult>('/query/epic?' + new URLSearchParams({ country })),
    screenshot: (appId: string) => sdk.http.blob('/query/screenshot?' + new URLSearchParams({ appId })),
    settings: () => sdk.http.get<Settings>('/admin/settings'),
    saveSettings: (settings: Settings) => sdk.http.request<Settings>('/admin/settings', { method: 'PUT', data: settings }),
    group: (connectionId: string, channelId: string) => sdk.http.get<GroupSettings>('/admin/group-settings?' + new URLSearchParams({ connectionId, channelId })),
    saveGroup: (group: GroupSettings) => sdk.http.request<GroupSettings>('/admin/group-settings', { method: 'PUT', data: group }),
    connections: () => sdk.http.get<Option[]>('/admin/options/connections'),
    groups: (connectionId: string) => sdk.http.get<Option[]>('/admin/options/groups?' + new URLSearchParams({ connectionId })),
  }
}
