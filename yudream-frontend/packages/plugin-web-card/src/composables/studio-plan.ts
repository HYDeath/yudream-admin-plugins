import type { AgentProposal, AgentSession, Site, TemplateDraftPreviewRequest, WorkspacePlan } from '../types'
import { validateTemplateCode } from './template-editor'

export function planOf(proposal: AgentProposal | null): WorkspacePlan | null {
  const value = proposal?.operations.find(operation => operation.target === 'workspace')?.value
  return value && typeof value === 'object' ? JSON.parse(JSON.stringify(value)) as WorkspacePlan : null
}

export function sessionTitle(session: AgentSession) {
  return session.title || session.messages.find(message => message.role === 'user')?.content.trim().slice(0, 60) || '新的网站卡片方案'
}

export function pathPatternError(pattern: string) {
  if (!pattern.trim()) return '请填写子路径规则，例如 /articles/{id} 或 /*'
  if (!pattern.startsWith('/') || /[?#]|:\/\//.test(pattern)) return '子路径规则必须以 / 开头，且不能包含域名、查询参数或锚点'
  if (/[{}]/.test(pattern.replace(/\{[\p{L}\p{N}_-]+\}/gu, ''))) return '子路径占位符格式无效，请使用 {id} 等非空名称'
  return ''
}

export function validatePlan(plan: WorkspacePlan) {
  if (!plan.site.name.trim()) return '请填写站点名称'
  if (!plan.site.hosts.length || plan.site.hosts.some(host => !/^[\w.-]+$/.test(host) || !host.trim())) return '域名只填写主机名，子路径请填写在路径规则中'
  const pathError = pathPatternError(plan.rules.detailUrlPattern)
  if (pathError) return pathError
  if (!plan.template.name.trim()) return '请填写模板名称'
  const codeError = validateTemplateCode(plan.template.mode, plan.template.structuredLayout || '{}', plan.template.html || '')
  if (codeError) return codeError
  if (!plan.rules.fields.length) return '至少需要一个解析字段'
  if (plan.rules.fields.some(field => !field.name.trim() || !field.expression.trim())) return '解析字段名称和表达式不能为空'
  if (new Set(plan.rules.fields.map(field => field.name.trim())).size !== plan.rules.fields.length) return '解析字段名称不能重复'
  if (plan.job && (!plan.job.sourceUrl.trim() || plan.job.intervalMinutes < 1)) return '开启采集后需要填写入口地址和有效间隔'
  if (plan.binding && (!plan.binding.connectionId || !plan.binding.channelId)) return '请选择定时推送连接和目标群'
  return ''
}

export function agentPreviewRequest(plan: WorkspacePlan, url: string): TemplateDraftPreviewRequest {
  const siteId = plan.site.id || 'agent-preview'
  const rules = { ...plan.rules, siteId }
  const site: Site = { ...plan.site, id: siteId, headerNames: [], createdAt: 0, updatedAt: 0 }
  return { siteId, url, site, rules, version: {
    templateId: plan.template.id || 'agent-preview-template', version: 0, parseRules: rules,
    mode: plan.template.mode, structuredLayout: plan.template.structuredLayout || '{}', html: plan.template.html || '',
    css: plan.template.css || '', fixture: plan.template.fixture || {}, origin: 'AGENT', summary: plan.summary,
    previewPassed: false, createdAt: 0,
  } }
}
