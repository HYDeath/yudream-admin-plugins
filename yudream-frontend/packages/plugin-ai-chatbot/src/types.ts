import type { YuDreamPluginAiAgentOption, YuDreamPluginAiModelOption, YuDreamPluginAiProviderOption } from '@yudream/plugin-sdk'

export interface ModelSelection { providerCode: string; modelCode: string }
export interface ModelPolicy extends ModelSelection { fallbackModels: ModelSelection[] }
export interface GroupPolicy { connectionId: string; channelId: string; enabled: boolean; chatEnabled: boolean; randomProbability: number; groupContextLimit: number; personalContextLimit: number; contextExpansionLimit: number; cooldownSeconds: number; hourlyReplyLimit: number; quietHoursStart: string | null; quietHoursEnd: string | null; systemPrompt: string; persona: string; randomToolCallingEnabled: boolean; longTermMemoryEnabled: boolean; semanticMemoryTopK: number; agentCode: string; providerCode?: string; modelCode?: string; profileProviderCode?: string; profileModelCode?: string; profileAnalysisMessageCount: number; profileAutoAnalysisIntervalMinutes: number; groupToolOpenAccess: boolean; mentionReplyInjection?: string; allowUnboundReplies: boolean; questionReply?: QuestionPolicy; media: MediaPolicy; conversation: ConversationPolicy; chatModels: ModelPolicy; memoryModels: ModelPolicy }
export interface Option { id: string; name: string; platform?: string | null; protocol?: string | null }
export type AiAgent = YuDreamPluginAiAgentOption
export type AiModelOption = YuDreamPluginAiModelOption
export type AiProviderOption = YuDreamPluginAiProviderOption
export interface DecisionProviderOption extends AiProviderOption { usage: 'chat' | 'decision'; protocol: string }
export interface MemoryFact { key: string; value: string; confidence?: number; approved?: boolean; updatedAt?: number }
export interface MemoryProfile { id: string; connectionId?: string; channelId?: string; userId?: string; platformUserId?: string; nickname?: string; avatar?: string; enabled?: boolean; summary?: string; personality?: string; interactionStyle?: string; tags?: string[]; facts?: MemoryFact[]; observedMessageCount?: number; replyTriggeredCount?: number; replyCompletedCount?: number; replyFailedCount?: number; lastActivityAt?: number; lastAnalyzedAt?: number; updatedAt?: number }
export interface ProfileObservation { content: string; occurredAt: number }
export interface MemoryProfilePage { records?: MemoryProfile[]; total?: number }
export interface MemoryProfileUpdate { id: string; enabled: boolean; summary: string; tags: string[]; facts: MemoryFact[] }
export interface ActivityFilters { from?: number; to?: number; connectionId?: string; channelId?: string; type?: string; user?: string; bucket?: 'day' | 'hour'; timezone?: string }
export interface ActivityOverview { total: number; success: number; failure: number; users: number; types: Record<string, number> }
export interface ActivityTimelinePoint { bucket: string; total: number; success: number; failure: number }
export interface ActivityHeatmapCell { dayOfWeek: number; hour: number; total: number; success: number }
export interface ActivityUserSummary { userId: string; platformUserId: string; total: number; success: number; failure: number; lastOccurredAt: number }
export interface ActivityEvent { id: string; occurredAt: number; connectionId: string; channelId: string; platformUserId: string; userId: string; type: string; mode: string; success: boolean }
export interface ActivityEventPage { items: ActivityEvent[]; total: number; page: number; size: number }

export interface ParticipationPolicy { providerUsage: 'chat' | 'decision'; providerCode: string; modelCode: string; interests: string; probabilityMin: number; probabilityMax: number; contextCharBudget: number; fallbackToChatOnFailure: boolean }
export interface TriggerProtection { enabled: boolean; protectGroupOwner: boolean; ownerUserIds: string[]; keywords: string[] }
export interface ConversationPolicy { /** 仅 @ 时响应；旧配置没有该字段时按开启处理。 */ mentionOnly: boolean; mode: 'NATURAL' | 'RANDOM' | 'MENTION'; mergeWindowMillis: number; maxWaitMillis: number; decisionIntervalSeconds: number; followUpSeconds: number; maxReplyMessages: number; replyIntervalMillis: number; contextCharBudget: number; providerCode: string; modelCode: string; participation: ParticipationPolicy; protection: TriggerProtection }
export interface QuestionPolicy { enabled: boolean; probability: number; cooldownSeconds: number }
export interface MediaPolicy { recognizeImages: boolean; collectStickers: boolean; stickerReplies: boolean; imageSearch: boolean }
export interface MediaSettings { visionEnabled: boolean; visionProviderCode: string; visionModelCode: string; gifStrategy: 'ALL' | 'SAMPLE'; maxGifFrames: number; maxImagesPerMessage: number; imageSearchEnabled: boolean; searchProvider: 'commons' | 'searxng'; searchEndpoint: string }
export interface Sticker { id: string; name: string; description: string; tags: string[]; contentType: string; byteSize: number; frameCount: number; frameCoverage: string; connectionId: string; channelId: string; source: 'UPLOAD' | 'COLLECTED'; enabled: boolean; createdAt: number; riskLevel?: string; riskReason?: string }
export interface StickerPage { items: Sticker[]; total: number; page: number; size: number }
export interface StickerFilters { query: string; source: string; status: string }
export interface StickerUpload { name: string; description: string; tags: string[]; connectionId: string; channelId: string; recognize: boolean; enabled: boolean }

export interface ProfileAnalysisStatus { status: 'DISABLED' | 'WAITING' | 'RUNNING' | 'COMPLETED' | 'FAILED'; enabled: boolean; intervalMinutes: number; requiredMessages: number; evidenceCount?: number; reason?: string; lastAttemptAt?: number; nextAttemptAt?: number; error?: string }
