import { computed, onMounted, onScopeDispose, ref, watch } from 'vue'
import { useYdModal, useYdToast } from '@yudream/components'
import type { YdAgentHarnessState, YdAgentSendRequest, YdAgentSession, YdChatMessage } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { createWebCardApi } from '../api/web-card-api'
import type { AgentProposal, AgentSession, Option, Site, SiteRouteRule, WorkspacePlan } from '../types'
import { errorText } from '../ui'
import { openAgentMessageStream } from './agent-message-stream'
import { agentPreviewRequest, planOf, sessionTitle, validatePlan } from './studio-plan'
import { DEFAULT_STRUCTURED_LAYOUT, normalizeStructuredLayout } from './template-editor'

export function useWebCardStudio(sdk: YuDreamPluginSdk) {
  const api = createWebCardApi(sdk), toast = useYdToast(), modal = useYdModal()
  const sessions = ref<AgentSession[]>([]), active = ref<AgentSession | null>(null)
  const sessionPage = ref(1), sessionSize = ref(10), sessionTotal = ref(0)
  const pending = ref<AgentProposal | null>(null), draft = ref<WorkspacePlan | null>(null)
  const appliedPlan = ref<WorkspacePlan | null>(null), savedDraft = ref('')
  const loading = ref(false), sending = ref(false), saving = ref(false), applying = ref(false), rejecting = ref(false)
  const mutatingSession = ref(false), stopping = ref(false), error = ref(''), streamError = ref(''), streamText = ref('')
  const connections = ref<Option[]>([]), groups = ref<Option[]>([]), groupError = ref('')
  const siteContextError = ref(''), credentialSite = ref<Site | null>(null), existingRoutes = ref<SiteRouteRule[]>([])
  const credentialText = ref(''), savingSecrets = ref(false)
  const preview = ref(''), previewUrl = ref(''), previewError = ref(''), previewing = ref(false)
  const previewFields = ref<Record<string, unknown>>({}), previewSignature = ref('')
  const panelView = ref<'design' | 'preview'>('design'), mobileView = ref<'chat' | 'design' | 'preview'>('chat')
  let contextEpoch = 0, previewEpoch = 0, siteEpoch = 0, alive = true
  let currentStream: ReturnType<typeof openAgentMessageStream> | undefined, streamId = '', lastRequest = ''

  const activeId = computed(() => active.value?.id || '')
  const dirty = computed(() => Boolean(draft.value) && JSON.stringify(draft.value) !== savedDraft.value)
  const busy = computed(() => sending.value || saving.value || applying.value || rejecting.value || mutatingSession.value || loading.value)
  const previewPlan = computed(() => draft.value || appliedPlan.value)
  const signature = computed(() => JSON.stringify({ url: previewUrl.value.trim(), plan: previewPlan.value }))
  const previewCurrent = computed(() => Boolean(preview.value) && signature.value === previewSignature.value)
  const agentSessions = computed<YdAgentSession[]>(() => sessions.value.map(session => ({
    id: String(session.id), title: sessionTitle(session), pinned: session.pinned,
    messageCount: session.messages.length, updatedAt: new Date(session.updatedAt).toISOString(),
  })))
  const messages = computed<YdChatMessage[]>(() => [
    ...(active.value?.messages || []).map((message, index) => ({
      id: `${activeId.value}-${index}`, role: message.role === 'user' ? 'user' as const : 'assistant' as const, content: message.content,
    })),
    ...(sending.value || streamText.value || streamError.value ? [{
      id: `${activeId.value}-stream`, role: 'assistant' as const, content: streamText.value || streamError.value,
      pending: sending.value, error: Boolean(streamError.value),
    }] : []),
  ])
  const harness = computed<YdAgentHarnessState>(() => ({
    name: '网站卡片设计 Agent', status: sending.value ? 'running' : streamError.value ? 'error' : 'idle',
  }))

  function syncProposal(proposal: AgentProposal | null) {
    pending.value = proposal
    const value = planOf(proposal)
    if (value) value.template.structuredLayout = normalizeStructuredLayout(value.template.structuredLayout || DEFAULT_STRUCTURED_LAYOUT)
    draft.value = value
    savedDraft.value = value ? JSON.stringify(value) : ''
  }

  function replaceSession(session: AgentSession) {
    const index = sessions.value.findIndex(value => value.id === session.id)
    if (index >= 0) sessions.value.splice(index, 1, session)
    if (activeId.value === session.id) active.value = session
  }

  function resetContext() {
    contextEpoch++; previewEpoch++; siteEpoch++
    previewing.value = false; preview.value = ''; previewError.value = ''; previewFields.value = {}; previewUrl.value = ''
    streamText.value = ''; streamError.value = ''; appliedPlan.value = null
    credentialSite.value = null; credentialText.value = ''; existingRoutes.value = []; siteContextError.value = ''
    syncProposal(null)
    mobileView.value = 'chat'; panelView.value = 'design'
  }

  async function refreshSession(id: string, epoch = contextEpoch) {
    const result = await api.session(id)
    if (!alive || epoch !== contextEpoch) return
    active.value = result.session
    replaceSession(result.session)
    syncProposal(result.proposal)
    if (result.streamId && !sending.value) void observeStream(id, result.streamId, epoch)
  }

  async function selectSession(id: string) {
    if (busy.value || id === activeId.value) return
    leaveDraft(async () => {
      resetContext(); loading.value = true; error.value = ''
      try { await refreshSession(id) }
      catch (cause) { error.value = errorText(cause, '加载会话失败') }
      finally { loading.value = false }
    })
  }

  function leaveDraft(action: () => void | Promise<void>) {
    if (!dirty.value) { void action(); return }
    modal.confirm({ title: '离开当前方案', content: '有尚未保存的方案修改，继续将放弃这些修改。', onConfirm: action })
  }

  async function loadSessions(selectFirst = false) {
    const page = await api.sessions(sessionPage.value, sessionSize.value)
    if (!alive) return
    sessions.value = page.records; sessionTotal.value = page.total
    if (selectFirst && page.records[0]?.id) await refreshSession(page.records[0].id)
  }

  async function changeSessionPage(page: number) {
    if (busy.value) return
    leaveDraft(async () => {
      resetContext(); active.value = null; loading.value = true; sessionPage.value = page; error.value = ''
      try { await loadSessions(true) }
      catch (cause) { error.value = errorText(cause, '加载会话失败') }
      finally { loading.value = false }
    })
  }

  function createSession() {
    if (busy.value) return
    leaveDraft(async () => {
      mutatingSession.value = true
      try {
        const session = await api.createSession({ siteId: '', templateId: '', agentCode: 'builtin-web-card-studio', messages: [], createdAt: 0, updatedAt: 0 })
        resetContext(); active.value = session; sessionPage.value = 1
        await loadSessions()
        if (!sessions.value.some(value => value.id === session.id)) sessions.value = [session, ...sessions.value.slice(0, sessionSize.value - 1)]
      } catch (cause) { toast.error(errorText(cause, '创建会话失败')) }
      finally { mutatingSession.value = false }
    })
  }

  function removeSession(session: YdAgentSession) {
    if (busy.value) return
    modal.confirm({ title: '删除会话', content: '将删除会话消息和待处理方案。已应用的站点、模板和任务会保留。', onConfirm: async () => {
      mutatingSession.value = true
      try {
        await api.deleteSession(session.id)
        const wasActive = activeId.value === session.id
        if (wasActive) { resetContext(); active.value = null }
        if (sessions.value.length === 1 && sessionPage.value > 1) sessionPage.value--
        await loadSessions(wasActive)
        toast.success('会话已删除')
      } catch (cause) { toast.error(errorText(cause, '删除会话失败')) }
      finally { mutatingSession.value = false }
    } })
  }

  async function updateSession(id: string, value: { title?: string; pinned?: boolean }) {
    if (busy.value) return false
    mutatingSession.value = true
    try { replaceSession(await api.updateSession(id, value)); return true }
    catch (cause) { toast.error(errorText(cause, '更新会话失败')); return false }
    finally { mutatingSession.value = false }
  }

  async function saveProposal(showSuccess = true) {
    if (!pending.value || !draft.value || saving.value) return false
    const validation = validatePlan(draft.value)
    if (validation) { toast.error(validation); return false }
    saving.value = true
    try {
      const result = await api.updateProposal(pending.value.id, draft.value)
      syncProposal(result)
      if (showSuccess) toast.success('方案修改已保存')
      return true
    } catch (cause) { toast.error(errorText(cause, '保存方案失败')); return false }
    finally { saving.value = false }
  }

  async function send(request: Pick<YdAgentSendRequest, 'text'>) {
    const content = request.text.trim(), id = activeId.value
    if (!id || !content || busy.value) return
    if (dirty.value && !await saveProposal(false)) return
    const epoch = contextEpoch
    lastRequest = content
    active.value!.messages.push({ role: 'user', content })
    streamText.value = ''; streamError.value = ''; sending.value = true
    const link = content.match(/https?:\/\/[^\s<>]+/)?.[0]?.replace(/[),.;!?，。；！？]+$/, '')
    if (link) previewUrl.value = link
    try {
      const started = await api.startAgentMessage(id, content)
      if (!alive || epoch !== contextEpoch) return
      await observeStream(id, started.streamId, epoch)
    } catch (cause) {
      if (alive && epoch === contextEpoch) {
        streamError.value = errorText(cause, 'Agent 请求失败')
        sending.value = false
      }
    }
  }

  async function observeStream(id: string, observedStreamId: string, epoch: number) {
    sending.value = true
    try {
      streamId = observedStreamId
      currentStream = openAgentMessageStream(api.agentMessageEventsUrl(streamId), {
        onDelta: delta => { if (alive && epoch === contextEpoch) streamText.value += delta },
        onComplete: content => { if (alive && epoch === contextEpoch) streamText.value = content || streamText.value },
        onProposal: proposal => {
          if (!alive || epoch !== contextEpoch) return
          syncProposal(proposal); panelView.value = 'design'
        },
        onWarning: warning => { if (alive && epoch === contextEpoch) toast.warning(warning) },
      })
      const result = await currentStream.done
      if (!alive || epoch !== contextEpoch) return
      await refreshSession(id, epoch)
      streamText.value = ''
      if (result.kind === 'proposal' && previewUrl.value) { await loadSiteContext(); void renderPreview() }
    } catch (cause) {
      if (!alive || epoch !== contextEpoch) return
      streamError.value = errorText(cause, 'Agent 处理失败')
      // Do not clear the optimistic user message or received text on a broken stream.
      toast.error(streamError.value)
    } finally {
      if (alive && epoch === contextEpoch) sending.value = false
      currentStream = undefined; streamId = ''
    }
  }

  async function retryMessage() {
    if (!activeId.value || busy.value) return
    loading.value = true
    streamError.value = ''
    try { await refreshSession(activeId.value) }
    catch (cause) { toast.error(errorText(cause, '恢复会话失败')); return }
    finally { loading.value = false }
    if (!sending.value && !pending.value && lastRequest) await send({ text: lastRequest })
  }

  async function stop() {
    if (!streamId || stopping.value) return
    stopping.value = true
    try { await api.cancelAgentMessage(streamId); currentStream?.close(); toast.success('已停止生成方案') }
    catch (cause) { toast.error(errorText(cause, '停止生成失败')) }
    finally { stopping.value = false }
  }

  async function renderPreview() {
    const url = previewUrl.value.trim()
    if (!url || previewing.value) return
    const epoch = ++previewEpoch, expected = signature.value, plan = previewPlan.value
    previewing.value = true; previewError.value = ''
    try {
      const result = plan ? await api.previewDraft(agentPreviewRequest(plan, url)) : await api.previewUrl(url)
      if (!alive || epoch !== previewEpoch || expected !== signature.value) return
      preview.value = `data:image/png;base64,${result.base64}`; previewFields.value = result.fields
      previewSignature.value = expected
    } catch (cause) {
      if (alive && epoch === previewEpoch && expected === signature.value) previewError.value = errorText(cause, '链接没有匹配可用的渲染规则')
    } finally { if (epoch === previewEpoch) previewing.value = false }
  }

  async function apply() {
    if (!pending.value || !draft.value || busy.value) return
    if (!await saveProposal(false)) return
    const id = pending.value!.id, plan = JSON.parse(JSON.stringify(draft.value)) as WorkspacePlan
    applying.value = true
    try {
      const version = await api.applyProposal(id), template = await api.template(version.templateId)
      appliedPlan.value = { ...plan, site: { ...plan.site, id: template.siteId }, template: { ...plan.template, id: template.id } }
      await refreshSession(activeId.value)
      await loadSiteContext()
      panelView.value = 'preview'; mobileView.value = 'preview'
      if (previewUrl.value) await renderPreview()
      toast.success('方案已应用为草稿，可在卡片模板中预览并发布')
    } catch (cause) { toast.error(errorText(cause, '应用方案失败')) }
    finally { applying.value = false }
  }

  async function reject() {
    if (!pending.value || busy.value) return
    rejecting.value = true
    try { await api.rejectProposal(pending.value.id); syncProposal(null); toast.success('方案已放弃') }
    catch (cause) { toast.error(errorText(cause, '放弃方案失败')) }
    finally { rejecting.value = false }
  }

  async function loadSiteContext() {
    const epoch = ++siteEpoch, plan = previewPlan.value
    siteContextError.value = ''; credentialSite.value = null; existingRoutes.value = []
    if (!plan) return
    try {
      let site: Site | undefined
      if (plan.site.id) site = (await api.site(plan.site.id)).site
      else for (let page = 1; ; page++) {
        const result = await api.sites(page, 200)
        site = result.records.find(site => site.hosts.some(host => plan.site.hosts.some(value => value.toLowerCase().replace(/\.$/, '') === host)))
        if (site || result.records.length < 200) break
      }
      const routes = site ? await api.routeRules(site.id) : []
      if (!alive || epoch !== siteEpoch) return
      credentialSite.value = site || null; existingRoutes.value = routes
      if (site && draft.value && !draft.value.site.id) {
        draft.value.site.id = site.id
        // Binding a host to an existing site is metadata, not an administrator edit.
        const saved = savedDraft.value ? JSON.parse(savedDraft.value) as WorkspacePlan : null
        if (saved) { saved.site.id = site.id; savedDraft.value = JSON.stringify(saved) }
      }
    } catch (cause) { if (alive && epoch === siteEpoch) siteContextError.value = errorText(cause, '加载站点已有规则失败') }
  }

  async function saveSecrets() {
    if (!credentialSite.value || savingSecrets.value) return false
    savingSecrets.value = true
    try {
      const headers: Record<string, string> = {}
      for (const line of credentialText.value.split(/\r?\n/).filter(line => line.trim())) {
        const index = line.indexOf(':')
        if (index < 1) throw new Error('Header 格式无效，请使用 名称: 值，每行一项')
        headers[line.slice(0, index).trim()] = line.slice(index + 1).trim()
      }
      if (!Object.keys(headers).length) throw new Error('请填写访问凭据')
      credentialSite.value = await api.saveSite({ ...credentialSite.value, accessMode: 'CUSTOM_HEADERS' }, headers)
      credentialText.value = ''; toast.success('访问凭据已安全保存'); return true
    } catch (cause) { toast.error(errorText(cause, '保存凭据失败')); return false }
    finally { savingSecrets.value = false }
  }

  watch(() => [previewPlan.value?.site.id, previewPlan.value?.site.hosts.join(',')], () => void loadSiteContext())
  watch(() => draft.value?.binding?.connectionId, async connectionId => {
    groups.value = []; groupError.value = ''
    if (!connectionId) return
    try {
      const options = await api.groups(connectionId)
      if (alive && draft.value?.binding?.connectionId === connectionId) groups.value = options
    } catch (cause) { if (draft.value?.binding?.connectionId === connectionId) groupError.value = errorText(cause, '加载目标群失败') }
  })
  async function load() {
    loading.value = true; error.value = ''
    try { await Promise.all([loadSessions(true), api.connections().then(options => { connections.value = options })]) }
    catch (cause) { error.value = errorText(cause, '加载工作台失败') }
    finally { loading.value = false }
    if (!error.value && !sessions.value.length) createSession()
  }
  onMounted(load)
  onScopeDispose(() => { alive = false; contextEpoch++; previewEpoch++; siteEpoch++; currentStream?.close(); credentialText.value = '' })

  return { active, activeId, sessions, agentSessions, messages, harness, sessionPage, sessionSize, sessionTotal,
    pending, draft, appliedPlan, dirty, busy, loading, sending, saving, applying, rejecting, stopping, mutatingSession, error,
    connections, groups, groupError, credentialSite, credentialText, savingSecrets, existingRoutes, siteContextError,
    preview, previewUrl, previewError, previewing, previewFields, previewCurrent, panelView, mobileView,
    load, selectSession, createSession, removeSession, updateSession, changeSessionPage, saveProposal, send, retryMessage, stop, renderPreview, apply, reject, saveSecrets }
}
