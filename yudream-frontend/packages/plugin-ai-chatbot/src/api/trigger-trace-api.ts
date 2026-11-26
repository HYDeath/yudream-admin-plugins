import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'

export interface TriggerTraceSummary {
  id: string
  connectionId: string
  channelId: string
  mode: string
  outcome: string
  reason: string
  error: string
  preview: string
  batchSize: number
  sentMessages: number
  startedAt: number | string
  finishedAt: number | string
  durationMillis: number | string
  traceId: string
}
export interface TriggerTraceStage { code: string; at: number | string; description: string; data: Record<string, unknown> }
export interface TriggerTraceDetail {
  summary: TriggerTraceSummary
  context: { role: string; messageId: string; sender: string; content: string }[]
  stages: TriggerTraceStage[]
}
export interface TriggerTracePage { items: TriggerTraceSummary[]; total: number; page: number; size: number; retentionDays: number; maxRecords: number }
export interface TriggerTraceFilters { connectionId: string; channelId: string; mode: string; outcome: string; query: string; from?: string; to?: string }
export function createTriggerTraceApi(sdk: YuDreamPluginSdk) {
  return {
    page: (filters: TriggerTraceFilters, page: number, size: number) => {
      const query = new URLSearchParams({ page: String(page), size: String(size) })
      for (const [key, value] of Object.entries(filters)) if (value) query.set(key, value)
      return sdk.http.get<TriggerTracePage>('/admin/trigger-traces?' + query)
    },
    detail: (id: string) => sdk.http.get<TriggerTraceDetail>('/admin/trigger-trace?id=' + encodeURIComponent(id)),
  }
}

export const outcomeOptions = [
  { value: 'RUNNING', label: '处理中' }, { value: 'REPLIED', label: '已回复' },
  { value: 'SKIPPED', label: '未回复' }, { value: 'BLOCKED', label: '策略拦截' },
  { value: 'FAILED', label: '失败' }, { value: 'PARTIAL', label: '部分发送' },
]
export const modeOptions = [
  { value: 'CHAT', label: '自然接话' }, { value: 'MENTION', label: '明确 @' },
  { value: 'RANDOM', label: '随机模式' }, { value: 'OBSERVE', label: '仅观察' },
]
export const outcomeLabel = (value: string) => outcomeOptions.find(row => row.value === value)?.label || value
export const modeLabel = (value: string) => modeOptions.find(row => row.value === value)?.label || value
export const outcomeVariant = (value: string): 'default' | 'secondary' | 'destructive' => value === 'FAILED' || value === 'PARTIAL' ? 'destructive' : value === 'REPLIED' ? 'default' : 'secondary'
const reasons: Record<string, string> = {
  SENT: '已确认送达', GROUP_DISABLED: '群策略未启用', CHAT_DISABLED: '本群聊天已关闭',
  CHAT_DISABLED_OR_CANCELLED: '聊天已关闭或本轮已取消', MENTION_REQUIRED: '当前仅回应明确 @',
  UNBOUND_NOT_ALLOWED: '未开启未绑定成员回复', QUIET_HOURS: '处于静默时段', TRIGGER_PROTECTED: '命中群触发保护', COOLDOWN: '处于回复冷却时间',
  HOURLY_LIMIT: '达到本群每小时回复上限', PROBABILITY_MISS: '本轮参与概率未命中',
  LISTEN_OR_LEAVE: '模型选择旁听或退场', UNBOUND_OPPORTUNITY: '没有对应本批消息的话题机会',
  ALREADY_ANSWERED: '相关消息已经回复', NO_ENGAGEMENT: '没有新的明确互动反馈',
  ALREADY_CONSIDERED: '同一次话题机会已判断', WAITING_FOR_FEEDBACK: '已参与，等待群友反馈',
  NO_MESSAGE_CANDIDATES: '没有可用于判断的消息标识', SESSION_UNAVAILABLE: '本轮状态已释放',
  INVALID_ASSESSMENT: '模型返回的结构化判断无效', PARTICIPATE: '本轮参与',
  NO_REPLY: '模型返回静默或空回复计划', DUPLICATE_CONTENT: '去重后没有新内容',
  STALE_DRAFT: '新消息使草稿过时或不宜发送', SEND_GUARD_STOPPED: '发送前策略或群聊进度已变化',
  TOOL_CATALOG: '已回复可用工具目录', CANCELLED: '本轮已取消', EXECUTION_ERROR: '处理异常',
  DECISION_ERROR: '接话判断请求失败', AGENT_ERROR: '内容生成或工具执行失败',
  DRAFT_CHECK_ERROR: '草稿复核请求失败', DELIVERY_ERROR: '平台发送失败', RUN_INTERRUPTED: '轮次超时或进程中断',
  TURN_TIMEOUT: '本轮回复超时，已停止生成', PLUGIN_DISABLED: '插件停用，本轮已结束',
  OPPORTUNITY_PENDING: '该机会正在生成或发送，等待本轮完成', DRAFT_REVIEW_SUPERSEDED: '复核期间消息持续更新，释放机会等待后续判断', CHAT_MODE_CHANGED: '聊天模式已修改',
}
export const reasonLabel = (value: string) => reasons[value] || value || '等待处理结果'
const values: Record<string, string> = {
  NEW: '新机会', FOLLOW_UP: '原问题的补充', REPEAT: '原表达的重复',
  PENDING: '生成或发送中', RETRYABLE: '未送达，可恢复', DECLINED: '抽样未命中', SENT: '已发送', CLOSED: '已关闭', NONE: '无机会',
  NEW_MESSAGE: '新的目标消息', EXACT_REPEAT: '相同消息或相同正文', MODEL_FOLLOW_UP: '模型认定为原问题补充', WINDOW_EXPIRED: '原机会窗口已结束', NEW_QUESTION_OR_TOPIC: '独立新问题或话题转折',
  REPLY: '进入回复', SKIP: '本轮跳过',
  JOIN: '加入新话题', CONTINUE: '回应群友接续', LISTEN: '继续旁听', LEAVE: '退出本话题',
  ENGAGED: '群友明确接话', NEUTRAL: '暂无明确反馈', IGNORED: '多次发言未获接续', STOP: '群友明确要求停止',
  PERSONA_INTEREST: '人格明确感兴趣', ENGAGEMENT: '已有明确互动', PROBABILITY: '普通话题概率参与',
  NOT_REACHED: '机会判断未通过，未抽样', INTEREST_BYPASS: '明确兴趣，直接参与（无需抽样）',
  ENGAGEMENT_BYPASS: '群友明确接续，直接参与（无需抽样）', RANDOM_HIT: '已抽样并命中', RANDOM_MISS: '已抽样但未命中',
}
export const fieldLabels: Record<string, string> = {
  batchSize: '本批消息数', mode: '触发模式', mentioned: '本批包含明确 @', mergeWindowMillis: '合并等待（毫秒）', maxWaitMillis: '最长等待（毫秒）',
  blockReason: '阻止原因', chatEnabled: '本群聊天', allowUnboundReplies: '允许未绑定成员', hourlyReplyLimit: '小时上限', cooldownSeconds: '冷却（秒）',
  providerUsage: '端点用途', provider: '判断 / 生成端点', model: '模型编码', historyMessageCount: '历史消息数', allowedTools: '允许的工具',
  fallbackToChatOnFailure: 'Jev 故障时允许聊天模型判断', fallback: '本次使用故障回退', primaryProvider: '原判断端点', primaryModel: '原判断模型', fallbackReason: '回退原因',
  modelAction: '模型原始参与建议', modelRelation: '模型建议的机会关系', finalAction: '程序最终动作',
  opportunityBoundary: '机会边界依据', opportunityStatus: '机会状态', opportunityAgeMillis: '机会已持续（毫秒）', reusedSampling: '复用已命中的抽样',
  attempt: '机会尝试序号', reviewAttempt: '本次草稿复核次数', reviewAttempts: '累计草稿复核次数', checkedRevision: '已核对的群聊进度',
  action: '参与方式', topic: '当前话题摘要', reply: '是否参与', probability: '最终参与概率', reason: '结果依据', respondTo: '回应的消息',
  interested: '话题兴趣匹配置信度', sameTopic: '同话题机会评分', feedback: '群友反馈', target: '回应候选', feedbackEvidence: '反馈候选',
  interestSupplementConfigured: '已传入兴趣补充', interestSupplementChars: '兴趣补充字符数', interestThreshold: '明确兴趣判定阈值',
  opportunityId: '话题机会消息', feedbackValid: '反馈有真实消息依据', freshFeedback: '本次为新反馈', interactionFactor: '互动调节因子',
  sameOpportunity: '延续同一话题机会', participationBasis: '参与依据', baseProbability: '本轮基础参与概率', randomRoll: '本轮抽样值',
  samplingStatus: '参与抽样阶段',
  runId: '宿主 AI 运行 ID', inputTokens: '输入 token', outputTokens: '输出 token', contextChars: '上下文字符数',
  agent: '配置的 Agent', toolsEnabled: '工具调用开关', status: '运行状态', toolCount: '返回的工具结果数', tools: '工具结果摘要',
  proposedMessages: '原始回复条数', remainingMessages: '去重后条数', drafts: '候选回复摘要', fresh: '草稿适宜评分',
  plannedMessages: '计划发送条数', replyIntervalMillis: '分条间隔（毫秒）', messageIds: '平台消息 ID', content: '发送内容摘要',
  sentMessages: '已确认发送条数', outcome: '轮次结果', type: '错误类型', message: '错误信息', failedStage: '失败前阶段',
}
export function fieldValue(key: string, value: unknown): string {
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (value == null || value === '') return key === 'provider' || key === 'model' || key === 'agent' ? '使用系统默认（以返回的运行信息为准）' : '—'
  if (typeof value === 'number' && ['probability', 'interested', 'interestThreshold', 'sameTopic', 'baseProbability', 'randomRoll', 'fresh'].includes(key)) return `${(value * 100).toFixed(1)}%`
  if (Array.isArray(value)) return value.map(row => typeof row === 'object' ? JSON.stringify(row) : String(row)).join('\n') || '无'
  if (typeof value === 'object') return JSON.stringify(value, null, 2)
  const text = String(value)
  if (key === 'reason' || key === 'blockReason') return reasonLabel(text)
  if (key === 'outcome') return outcomeLabel(text)
  if (key === 'mode') return modeLabel(text)
  return values[text] || text
}
