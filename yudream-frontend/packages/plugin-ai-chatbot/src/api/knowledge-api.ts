import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AiProviderOption, ModelPolicy, Option } from '../types'

export interface KnowledgeEvidence { id: string; author: string; text: string; url: string; occurredAt: number }
export interface KnowledgeEntry {
  id: string; connectionId: string; channelId: string; subject: string; kind: string; aliases: string[]
  relation: string; content: string; relatedSubject: string; context: string; source: string
  evidence: KnowledgeEvidence[]; confidence: number; status: string; locked: boolean
  revision: number; createdAt: number; updatedAt: number; updatedBy: string
}
export type KnowledgeSave = Pick<KnowledgeEntry, 'id' | 'connectionId' | 'channelId' | 'subject' | 'kind' | 'aliases' | 'relation' | 'content' | 'relatedSubject' | 'context' | 'status' | 'locked' | 'revision'>
export interface KnowledgeFilters { connectionId: string; channelId: string; query: string; kind: string; status: string }
export interface KnowledgeGroupSettings { connectionId: string; channelId: string; enabled: boolean; autoExtract: boolean; intervalMinutes: number; batchSize: number; recallLimit: number }
export interface KnowledgeTrendSettings { enabled: boolean; sources: string[]; intervalHours: number; dailyLimit: number; enrichWeb: boolean; searchEndpoint: string; providerCode: string; modelCode: string; models: ModelPolicy }
export interface KnowledgeStatus { running: boolean; lastAttemptAt: number; lastSuccessAt: number; error: string; processed: number; pending: number; dropped: number; lastLearned: number; consecutiveFailures: number; nextRetryAt: number; lastRejected: number }
export interface KnowledgeSourceStatus { source: string; lastAttemptAt: number; lastSuccessAt: number; error: string; count: number }
export interface KnowledgeIndexSettings { graphEnabled: boolean; vectorEnabled: boolean; providerCode: string; modelCode: string }
export interface KnowledgeIndexStatus { running: boolean; graphAvailable: boolean; vectorAvailable: boolean; graphMessage: string; vectorMessage: string; models: { providerCode: string; providerName: string; modelCode: string; modelName: string }[]; pendingScopes: number; lastAttemptAt: number; lastSuccessAt: number; error: string }
export const kindOptions = [{ label: '人物 / 角色', value: 'PERSON' }, { label: '网络梗 / 流行语', value: 'MEME' }, { label: '事物 / 项目', value: 'THING' }, { label: '知识', value: 'KNOWLEDGE' }, { label: '群', value: 'GROUP' }, { label: '其他', value: 'OTHER' }]
export const statusOptions = [{ label: '可用于回答', value: 'ACTIVE' }, { label: '待确认', value: 'PENDING' }, { label: '存在冲突', value: 'CONFLICT' }]
export const sourceOptions = [{ label: '微博', value: 'weibo' }, { label: '贴吧', value: 'tieba' }, { label: '抖音', value: 'douyin' }, { label: 'B 站鬼畜榜', value: 'bilibili' }]
const base = '/admin/knowledge'
const scope = (connectionId: string, channelId: string) => new URLSearchParams({ connectionId, channelId }).toString()
export function createKnowledgeApi(sdk: YuDreamPluginSdk) {
  return {
    page: (filters: KnowledgeFilters, page: number, size: number) => sdk.http.get<{ items: KnowledgeEntry[]; total: number }>(base + '?' + new URLSearchParams({ ...filters, page: String(page), size: String(size) })),
    save: (entry: KnowledgeSave) => sdk.http.request<KnowledgeEntry>(base + '/entry', { method: 'PUT', data: entry }),
    delete: (entry: KnowledgeEntry) => sdk.http.request(base + '/entry?' + new URLSearchParams({ id: entry.id, revision: String(entry.revision), preventRelearn: 'true' }), { method: 'DELETE' }),
    connections: () => sdk.http.get<Option[]>(base + '/options/connections'),
    groups: (connectionId: string) => sdk.http.get<Option[]>(base + '/options/groups?' + new URLSearchParams({ connectionId })),
    providers: () => sdk.http.get<AiProviderOption[]>(base + '/options/providers'),
    groupSettings: (connectionId: string, channelId: string) => sdk.http.get<KnowledgeGroupSettings>(base + '/group-settings?' + scope(connectionId, channelId)),
    saveGroupSettings: (settings: KnowledgeGroupSettings) => sdk.http.request<KnowledgeGroupSettings>(base + '/group-settings', { method: 'PUT', data: settings }),
    status: (connectionId: string, channelId: string) => sdk.http.get<KnowledgeStatus>(base + '/status?' + scope(connectionId, channelId)),
    extract: (connectionId: string, channelId: string) => sdk.http.post<KnowledgeStatus>(base + '/extract?' + scope(connectionId, channelId)),
    trendSettings: () => sdk.http.get<KnowledgeTrendSettings>(base + '/trend-settings'),
    saveTrendSettings: (settings: KnowledgeTrendSettings) => sdk.http.request<KnowledgeTrendSettings>(base + '/trend-settings', { method: 'PUT', data: settings }),
    collect: () => sdk.http.post<KnowledgeStatus>(base + '/collect'),
    sources: () => sdk.http.get<KnowledgeSourceStatus[]>(base + '/sources'),
    indexSettings: () => sdk.http.get<KnowledgeIndexSettings>(base + '/index-settings'),
    saveIndexSettings: (settings: KnowledgeIndexSettings) => sdk.http.request<KnowledgeIndexSettings>(base + '/index-settings', { method: 'PUT', data: settings }),
    indexStatus: () => sdk.http.get<KnowledgeIndexStatus>(base + '/index-status'),
    rebuildIndexes: () => sdk.http.post<KnowledgeIndexStatus>(base + '/rebuild-indexes'),
  }
}
