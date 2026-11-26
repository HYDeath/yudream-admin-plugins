<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { ActionMenuItem, TableColumn } from '@yudream/components'
import type { Option } from '../types'
import type { KnowledgeEntry, KnowledgeFilters, KnowledgeSave, KnowledgeStatus } from '../api/knowledge-api'
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { YdAlert, YdButton, YdDrawer, YdDropdown, YdEmpty, YdFilterSelect, YdForm, YdFormItem, YdInput, YdInputTag, YdListToolbar, YdLoadingOverlay, YdPagination, YdResponsiveEnhancedTable, YdResult, YdSegmented, YdSelect, YdSwitch, YdTablePageLayout, YdTag, YdTextarea, useYdModal, useYdToast } from '@yudream/components'
import { createKnowledgeApi, kindOptions, statusOptions } from '../api/knowledge-api'
import { formatDateTime } from '../utils/format'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createKnowledgeApi(props.sdk), toast = useYdToast(), modal = useYdModal(), router = useRouter()
const scope = ref('GROUP'), connectionId = ref(''), channelId = ref('')
const connections = ref<Option[]>([]), groups = ref<Option[]>([])
const connectionOptions = computed(() => connections.value.map(row => ({ label: row.name, value: row.id })))
const groupOptions = computed(() => groups.value.map(row => ({ label: `${row.name}（${row.id}）`, value: row.id })))
const filters = reactive({ query: '', kind: '', status: '' })
const applied = reactive({ ...filters })
const pager = reactive({ page: 1, size: 20, total: 0 })
const rows = ref<KnowledgeEntry[]>([]), loading = ref(false), saving = ref(false), error = ref(''), open = ref(false)
const selected = ref<KnowledgeEntry | null>(null)
const job = ref<KnowledgeStatus | null>(null), statusError = ref(''), submitting = ref(false)
const filtersOpen = ref(true)
const collectionEnabled = ref(true), autoExtract = ref(true)
const ready = computed(() => scope.value === 'PUBLIC' || !!(connectionId.value && channelId.value))
const draft = reactive<KnowledgeSave>({ id: '', connectionId: '', channelId: '', subject: '', kind: 'KNOWLEDGE', aliases: [], relation: '', content: '', relatedSubject: '', context: '', status: 'ACTIVE', locked: true, revision: 0 })
const columns: TableColumn<KnowledgeEntry>[] = [
  { accessorKey: 'subject', header: '对象与别称', minWidth: 170, fixed: 'left' },
  { accessorKey: 'content', header: '关系与记忆内容', minWidth: 260 },
  { accessorKey: 'status', header: '状态与来源', minWidth: 145 },
  { accessorKey: 'updatedAt', header: '更新时间', minWidth: 150, defaultHidden: true },
]
const actions: ActionMenuItem<KnowledgeEntry>[] = [
  { label: '核对并确认', icon: 'i-ri:check-line', visible: row => row.status !== 'ACTIVE', disabled: () => saving.value, onClick: row => edit(row, true) },
  { label: '查看 / 修正', icon: 'i-ri:edit-line', disabled: () => saving.value, onClick: row => edit(row) },
  { label: '删除并阻止重新学习', icon: 'i-ri:delete-bin-line', danger: true, disabled: () => saving.value, onClick: row => remove(row) },
]
const pageActions = computed(() => [[
  { label: '补充记忆', icon: 'i-ri:add-line', disabled: !ready.value || loading.value, handle: () => edit() },
  { label: '采集与整理设置', icon: 'i-ri:settings-3-line', handle: () => router.push('/platform/plugins/ai-chatbot/admin/knowledge-settings') },
]])
const emptyText = computed(() => {
  if (applied.query || applied.kind || applied.status) return '没有符合筛选条件的记忆，请调整筛选条件。'
  if (!collectionEnabled.value) return scope.value === 'GROUP' ? '本群记忆已停用，可在采集与整理设置中开启。' : '公共采集已停用，可在采集与整理设置中开启。'
  if (job.value?.error) return scope.value === 'GROUP' ? '最近整理失败，待整理的群消息仍保留。可立即重试或等待后台恢复。' : '最近公共采集失败，可立即重试或等待后台恢复。'
  if (job.value?.running) return '正在后台整理，完成后会自动更新列表。'
  if (job.value?.pending) return autoExtract.value ? '消息正在等待后台整理，也可以立即整理。' : '自动整理已关闭，可立即整理已记录的消息。'
  if (job.value?.lastSuccessAt && !job.value.lastLearned) return '最近一批未提取到可保留的长期事实。后续消息仍会继续整理，也可手动补充。'
  return scope.value === 'GROUP' ? '尚无长期记忆。请确认群聊策略和本群记忆已启用，收到新消息后会进入整理队列。' : '尚无公共知识，可立即采集或手动补充。'
})
let listRequest = 0, groupRequest = 0, statusRequest = 0, disposed = false
let statusTimer: ReturnType<typeof setTimeout> | undefined
const label = (options: { value: string; label: string }[], value: string) => options.find(row => row.value === value)?.label || value
const sourceLabel = (value: string) => ({ CHAT: '群聊提取', WEB: '网络采集', MANUAL: '管理员补充' }[value] || value)
const causeText = (cause: unknown) => cause instanceof Error ? cause.message : '请求失败，请稍后重试'
function scopeFilters(): KnowledgeFilters {
  return { ...applied, connectionId: scope.value === 'PUBLIC' ? '' : connectionId.value, channelId: scope.value === 'PUBLIC' ? '' : channelId.value }
}
async function load() {
  const request = ++listRequest
  error.value = ''
  if (!ready.value) { rows.value = []; pager.total = 0; loading.value = false; return }
  loading.value = true; error.value = ''
  try { const page = await api.page(scopeFilters(), pager.page, pager.size); if (request === listRequest) { rows.value = page.items; pager.total = page.total } }
  catch (cause) { if (request === listRequest) error.value = causeText(cause) }
  finally { if (request === listRequest) loading.value = false }
}
function search() { Object.assign(applied, filters); pager.page = 1; load() }
async function loadConnections() {
  try { const result = await api.connections(); if (!disposed) connections.value = result }
  catch (cause) { if (!disposed) error.value = causeText(cause) }
}
function scheduleStatus() {
  if (statusTimer) clearTimeout(statusTimer)
  if (!disposed && ready.value) statusTimer = setTimeout(() => loadStatus(), job.value?.running ? 3000 : 15000)
}
async function loadStatus(withSettings = false) {
  const request = ++statusRequest
  if (!ready.value || disposed) return
  const connection = scope.value === 'PUBLIC' ? '' : connectionId.value, channel = scope.value === 'PUBLIC' ? '' : channelId.value
  try {
    const [status, settings] = await Promise.all([api.status(connection, channel), withSettings ? (scope.value === 'PUBLIC' ? api.trendSettings() : api.groupSettings(connection, channel)) : Promise.resolve(null)])
    if (request !== statusRequest || disposed) return
    const changed = job.value && job.value.lastSuccessAt !== status.lastSuccessAt
    job.value = status; statusError.value = ''
    if (settings) { collectionEnabled.value = settings.enabled; autoExtract.value = 'autoExtract' in settings ? settings.autoExtract : true }
    if (changed) load()
  } catch (cause) { if (request === statusRequest && !disposed) statusError.value = causeText(cause) }
  finally { if (request === statusRequest && !disposed) scheduleStatus() }
}
async function run() {
  if (submitting.value || job.value?.running || !ready.value) return
  submitting.value = true
  const request = statusRequest
  try {
    const status = scope.value === 'PUBLIC' ? await api.collect() : await api.extract(connectionId.value, channelId.value)
    if (request !== statusRequest || disposed) return
    job.value = status; toast.success('后台任务已提交'); scheduleStatus()
  } catch (cause) { if (request === statusRequest && !disposed) toast.error(causeText(cause)) }
  finally { submitting.value = false }
}
watch(connectionId, async value => {
  const request = ++groupRequest; channelId.value = ''; groups.value = []; rows.value = []; pager.total = 0
  if (!value) return
  try { const result = await api.groups(value); if (request === groupRequest) groups.value = result }
  catch (cause) { if (request === groupRequest) error.value = causeText(cause) }
})
watch([scope, connectionId, channelId], () => {
  if (statusTimer) clearTimeout(statusTimer)
  statusRequest++; job.value = null; statusError.value = ''; collectionEnabled.value = true; autoExtract.value = true
  open.value = false; rows.value = []; pager.page = 1; pager.total = 0; load(); loadStatus(true)
})
function edit(row?: KnowledgeEntry, confirm = false) {
  selected.value = row || null
  Object.assign(draft, row ? { ...row, aliases: [...row.aliases], locked: true } : { id: '', connectionId: scope.value === 'PUBLIC' ? '' : connectionId.value, channelId: scope.value === 'PUBLIC' ? '' : channelId.value, subject: '', kind: 'KNOWLEDGE', aliases: [], relation: '', content: '', relatedSubject: '', context: '', status: 'ACTIVE', locked: true, revision: 0 })
  if (confirm) draft.status = 'ACTIVE'
  open.value = true
}
async function save() {
  if (saving.value) return
  if (!draft.subject.trim() || !draft.relation.trim() || !draft.content.trim()) { toast.error('请填写对象、关系和记忆内容'); return }
  saving.value = true
  try {
    const value: KnowledgeSave = { id: draft.id, connectionId: draft.connectionId, channelId: draft.channelId, subject: draft.subject.trim(), kind: draft.kind, aliases: [...draft.aliases], relation: draft.relation.trim(), content: draft.content.trim(), relatedSubject: draft.relatedSubject.trim(), context: draft.context.trim(), status: draft.status, locked: draft.locked, revision: draft.revision }
    await api.save(value); toast.success('记忆已保存'); open.value = false; await load()
  }
  catch (cause) { toast.error(causeText(cause)) }
  finally { saving.value = false }
}
function remove(row: KnowledgeEntry) {
  modal.confirm({ title: '删除并阻止重新学习', content: `删除“${row.subject} · ${row.relation}”后，会屏蔽该对象在此语境下的同类自动断言。管理员仍可重新添加。`, onConfirm: async () => {
    try { await api.delete(row); toast.success('记忆已删除并屏蔽自动重建'); if (rows.value.length === 1 && pager.page > 1) pager.page--; await load() }
    catch (cause) { toast.error(causeText(cause)) }
  } })
}
function safeUrl(url: string) { try { const parsed = new URL(url); return ['http:', 'https:'].includes(parsed.protocol) ? parsed.href : '' } catch { return '' } }
onMounted(() => { filtersOpen.value = !window.matchMedia('(max-width: 768px)').matches; loadConnections() })
onUnmounted(() => { disposed = true; listRequest++; groupRequest++; statusRequest++; if (statusTimer) clearTimeout(statusTimer) })
</script>

<template>
  <YdTablePageLayout title="群长期记忆" :show-search="false" class="knowledge-page">
    <template #actions>
      <YdListToolbar class="knowledge-toolbar">
        <template #title><div class="flex flex-wrap items-center gap-2"><span>记忆条目 · {{ pager.total }}</span><YdButton size="sm" variant="ghost" :aria-expanded="filtersOpen" @click="filtersOpen = !filtersOpen">{{ filtersOpen ? '收起筛选' : '展开筛选' }}</YdButton></div></template>
        <template #views><YdSegmented v-model="scope" :options="[{ label: '当前群记忆', value: 'GROUP' }, { label: '公共热梗与知识', value: 'PUBLIC' }]" aria-label="记忆范围" /></template>
        <template #search><span v-show="filtersOpen" class="min-w-0"><YdInput v-model="filters.query" clearable placeholder="搜索对象、别称、关系或内容" aria-label="搜索对象、别称、关系或内容" @keydown.enter="search" @clear="search" /></span></template>
        <template #filters>
          <template v-if="filtersOpen">
          <YdFilterSelect v-if="scope === 'GROUP'" v-model="connectionId" :width="'100%'" :min-width="0" :options="connectionOptions" placeholder="选择机器人连接" />
          <YdFilterSelect v-if="scope === 'GROUP'" v-model="channelId" :width="'100%'" :min-width="0" :options="groupOptions" :disabled="!connectionId" placeholder="选择群聊" />
          <YdFilterSelect v-model="filters.kind" :width="'100%'" :min-width="0" :options="[{ label: '全部对象类型', value: '' }, ...kindOptions]" placeholder="全部对象类型" />
          <YdFilterSelect v-model="filters.status" :width="'100%'" :min-width="0" :options="[{ label: '全部状态', value: '' }, ...statusOptions]" placeholder="全部状态" />
          </template>
        </template>
        <template #actions>
          <YdButton v-if="filtersOpen" variant="outline" @click="Object.assign(filters, { query: '', kind: '', status: '' }); search()">重置</YdButton>
          <YdButton v-if="filtersOpen" :loading="loading" @click="search">筛选</YdButton>
          <YdDropdown :items="pageActions" align="end"><YdButton variant="outline" aria-label="更多记忆操作">更多</YdButton></YdDropdown>
        </template>
      </YdListToolbar>
    </template>
    <template #table>
      <div class="knowledge-table-content">
        <section v-if="ready" class="knowledge-diagnostics" aria-label="记忆整理状态" aria-live="polite">
          <YdAlert v-if="statusError" variant="destructive" title="整理状态读取失败"><p>{{ statusError }}</p><YdButton variant="outline" @click="loadStatus(true)">重试</YdButton></YdAlert>
          <template v-else-if="job">
            <div class="flex flex-wrap items-center justify-between gap-2 text-sm">
              <div class="min-w-0">
                <p><YdTag :variant="job.error ? 'destructive' : 'secondary'">{{ job.running ? '正在整理' : !collectionEnabled ? '已停用' : job.error ? '等待重试' : scope === 'GROUP' && !autoExtract ? '手动整理' : '自动整理已开启' }}</YdTag><span v-if="scope === 'GROUP'" class="ml-2">待整理 {{ job.pending }} 条 · 已处理 {{ job.processed }} 条消息</span><span v-else class="ml-2">已处理 {{ job.processed }} 个候选</span></p>
                <p class="mt-1 text-xs text-muted-foreground">最近成功：{{ job.lastSuccessAt ? formatDateTime(job.lastSuccessAt) : '尚未成功整理' }}<span v-if="job.lastSuccessAt && !job.error"> · 最近一批更新 {{ job.lastLearned }} 条记忆</span><span v-if="job.dropped"> · 缓冲溢出 {{ job.dropped }} 条</span></p>
              </div>
              <YdButton variant="outline" :loading="submitting || job.running" :disabled="!collectionEnabled || (scope === 'GROUP' && !job.pending)" @click="run">{{ scope === 'PUBLIC' ? '立即采集' : job.error ? '重试整理' : '立即整理' }}</YdButton>
            </div>
            <YdAlert v-if="job.error" variant="destructive" title="最近整理失败" class="mt-2"><p>{{ job.error }}</p><p v-if="job.nextRetryAt" class="text-sm">已连续失败 {{ job.consecutiveFailures }} 次，预计 {{ formatDateTime(job.nextRetryAt) }} 自动重试。{{ scope === 'GROUP' ? '待整理消息仍保留。' : '' }}</p></YdAlert>
            <YdAlert v-if="job.lastRejected" title="部分条目未采纳" :description="`最近一批有 ${job.lastRejected} 条断言在修正后仍缺少有效依据，已跳过；其他有依据的条目已处理。`" class="mt-2" />
          </template>
        </section>
        <div class="knowledge-table-body">
          <YdResult v-if="error" status="error" title="读取失败" :description="error"><template #extra><YdButton @click="loadConnections(); load()">重试</YdButton></template></YdResult>
          <YdEmpty v-else-if="!ready" title="先选择机器人和群聊" description="也可以切换到公共热梗与知识，查看网络采集的条目。" />
          <YdLoadingOverlay v-else :loading="loading">
            <YdResponsiveEnhancedTable :columns="columns" :data="rows" :actions="actions" row-key="id" column-visibility :empty-text="emptyText">
              <template #cell-subject="{ row }"><p class="font-medium">{{ row.original.subject }}</p><p class="text-xs text-muted-foreground">{{ label(kindOptions, row.original.kind) }}</p><p class="break-words text-sm">{{ row.original.aliases.join('、') }}</p></template>
              <template #cell-content="{ row }"><p class="text-sm text-muted-foreground">{{ row.original.relation }}<span v-if="row.original.relatedSubject"> → {{ row.original.relatedSubject }}</span></p><p class="line-clamp-3 whitespace-pre-wrap break-words">{{ row.original.content }}</p><p v-if="row.original.context" class="text-xs text-muted-foreground">语境：{{ row.original.context }}</p></template>
              <template #cell-status="{ row }"><YdTag :variant="row.original.status === 'ACTIVE' ? 'default' : 'secondary'">{{ label(statusOptions, row.original.status) }}</YdTag><p class="mt-1 text-xs">{{ sourceLabel(row.original.source) }} · {{ row.original.locked ? '人工锁定' : '自动维护' }}</p><p class="text-xs text-muted-foreground">可信程度 {{ Math.round(row.original.confidence * 100) }}%</p></template>
              <template #cell-updatedAt="{ row }">{{ formatDateTime(row.original.updatedAt) }}</template>
            </YdResponsiveEnhancedTable>
          </YdLoadingOverlay>
        </div>
      </div>
    </template>
    <template #footer><YdPagination v-model:page="pager.page" v-model:size="pager.size" :total="pager.total" @page-change="load" @size-change="pager.page = 1; load()" /></template>
  </YdTablePageLayout>
  <YdDrawer v-model="open" :title="selected ? '查看与修正记忆' : '补充长期记忆'" content-class="w-full sm:max-w-[720px]" :close-on-click-overlay="!saving" :close-on-press-escape="!saving" :closable="!saving">
    <div class="grid gap-4 overflow-y-auto">
      <YdAlert v-if="selected && selected.status !== 'ACTIVE'" :title="selected.status === 'CONFLICT' ? '核对冲突后确认' : '核对原文后确认'" description="请核对来源是否支持整条记忆。保存为“可用于回答”后会参与检索，同一对象、语境和属性下的旧冲突断言会退出回答；默认锁定以保留人工确认结果。" />
      <YdForm :model="draft" layout="vertical">
        <div class="grid gap-x-4 md:grid-cols-2">
          <YdFormItem label="对象名称" required><YdInput v-model="draft.subject" :maxlength="100" :disabled="saving" placeholder="人物、梗、项目或任意对象" /></YdFormItem>
          <YdFormItem label="对象类型"><YdSelect v-model="draft.kind" :options="kindOptions" :disabled="saving" /></YdFormItem>
        </div>
        <YdFormItem label="别称"><YdInputTag v-model="draft.aliases" :disabled="saving" placeholder="输入别称并回车" /></YdFormItem>
        <div class="grid gap-x-4 md:grid-cols-2">
          <YdFormItem label="关系 / 属性" required><YdInput v-model="draft.relation" :maxlength="80" :disabled="saving" placeholder="如：爱好、群主、含义" /></YdFormItem>
          <YdFormItem label="关联对象"><YdInput v-model="draft.relatedSubject" :maxlength="100" :disabled="saving" placeholder="可填写自由对象名称" /></YdFormItem>
        </div>
        <YdFormItem label="记忆内容" required><YdTextarea v-model="draft.content" :rows="4" :maxlength="1200" :disabled="saving" /></YdFormItem>
        <YdFormItem label="适用语境 / 义项" extra="同名梗有多个含义时，分别说明使用场景。"><YdInput v-model="draft.context" :maxlength="200" :disabled="saving" /></YdFormItem>
        <YdFormItem label="状态"><YdSelect v-model="draft.status" :options="statusOptions" :disabled="saving" /></YdFormItem>
        <YdFormItem label="锁定人工修正" extra="锁定后，自动分析不会覆盖或增加同一对象、语境与属性的其他断言。"><YdSwitch v-model="draft.locked" :disabled="saving" aria-label="锁定人工修正" /></YdFormItem>
      </YdForm>
      <section v-if="selected?.evidence.length" class="grid gap-3 border-t pt-4">
        <h3 class="font-medium">来源依据 · 可信程度 {{ Math.round(selected.confidence * 100) }}%</h3>
        <article v-for="(item, index) in selected.evidence" :key="`${item.id}-${index}`" class="grid gap-1 rounded border p-3">
          <p class="text-xs text-muted-foreground">{{ item.author || '未知发言者' }} · {{ formatDateTime(item.occurredAt) }} · {{ item.id }}</p>
          <blockquote class="whitespace-pre-wrap break-words text-sm">{{ item.text }}</blockquote>
          <a v-if="safeUrl(item.url)" :href="safeUrl(item.url)" target="_blank" rel="noopener noreferrer" class="break-all text-sm underline">查看原始来源</a>
        </article>
      </section>
      <YdAlert v-if="selected" :description="`最后维护者：${selected.updatedBy} · 修订 ${selected.revision}`" />
    </div>
    <template #footer><YdButton variant="outline" :disabled="saving" @click="open = false">取消</YdButton><YdButton :loading="saving" @click="save">{{ selected && selected.status !== 'ACTIVE' && draft.status === 'ACTIVE' ? '确认用于回答' : '保存记忆' }}</YdButton></template>
  </YdDrawer>
</template>

<style scoped>
.knowledge-page :deep(.yd-table-page-layout__toolbar) { align-items: stretch; }
.knowledge-page :deep(.yd-table-page-layout__tabs:empty) { display: none; }
.knowledge-page :deep(.yd-table-page-layout__actions) { width: 100%; min-width: 0; align-items: flex-end; }
.knowledge-toolbar { flex: 1; min-width: 0; }
.knowledge-toolbar :deep(.yd-list-toolbar__actions) { grid-column: -2 / -1; }
.knowledge-table-content { display: flex; flex-direction: column; min-height: 0; }
.knowledge-diagnostics { flex: 0 0 auto; padding: 12px 16px; border-bottom: 1px solid var(--color-border-2); }
.knowledge-table-body { flex: 1; min-height: 0; overflow: auto; }
</style>
