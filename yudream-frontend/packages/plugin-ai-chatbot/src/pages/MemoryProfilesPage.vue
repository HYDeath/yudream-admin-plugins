<script setup lang="ts">
import { YdLoadingOverlay } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { MemoryFact, MemoryProfile } from '../types'
import { computed, onMounted, reactive, ref } from 'vue'
import { YdAlert, YdAvatar, YdButton, YdCard, YdInput, YdLoading, YdPageHeader, YdPageMain, YdPagination, YdResponsiveEnhancedTable, YdTag, YdTextarea, useYdModal, useYdToast, type ActionMenuItem, type TableColumn } from '@yudream/components'
import { createAiChatbotApi } from '../api/ai-chatbot-api'
import FactsEditor from '../components/FactsEditor.vue'
import { formatDateTime, formatPercent } from '../utils/format'

const SYSTEM_FACT_KEY = 'recent_message'
const MAX_TAGS = 20

type Profile = Required<MemoryProfile> & { facts: Required<MemoryFact>[] }
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAiChatbotApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const rows = ref<Profile[]>([])
const loading = ref(false)
const pager = reactive({ page: 1, size: 12, total: 0 })
const view = ref<'list' | 'review'>('list')
const selected = ref<Profile | null>(null)
const draft = ref<Profile | null>(null)
const editableFacts = ref<Required<MemoryFact>[]>([])
const tagInput = ref('')
const saving = ref(false)
const analyzing = ref(false)
const analyzingAll = ref(false)
const detailLoading = ref(false)
const error = ref('')
const busy = computed(() => saving.value || analyzing.value || analyzingAll.value || detailLoading.value)
const columns: TableColumn<Profile>[] = [
  { id: 'identity', header: '用户', fixed: 'left', minWidth: 220 },
  { id: 'summary', header: '画像摘要', minWidth: 260 },
  { id: 'enabled', header: '状态', width: 100 },
  { id: 'activity', header: '最后活动', width: 180 },
]
const rowActions: ActionMenuItem<Profile>[] = [
  { label: '审阅画像', onClick: row => openReview(row), disabled: () => busy.value },
  { label: row => row.enabled ? '停用' : '启用', onClick: row => toggle(row), disabled: () => busy.value },
  { label: '删除', danger: true, onClick: row => remove(row), disabled: () => busy.value },
]

const systemFacts = computed(() => (selected.value?.facts || []).filter(fact => fact.key === SYSTEM_FACT_KEY))

function normalizeFact(fact: MemoryFact): Required<MemoryFact> { return { key: fact.key || '', value: fact.value || '', confidence: fact.confidence ?? 1, approved: fact.approved ?? true, updatedAt: fact.updatedAt ?? 0 } }
function normalizeProfile(profile: MemoryProfile): Profile {
  return {
    id: profile.id, connectionId: profile.connectionId || '', channelId: profile.channelId || '', userId: profile.userId || '',
    platformUserId: profile.platformUserId || '', nickname: profile.nickname || '', avatar: profile.avatar || '', enabled: profile.enabled ?? true,
    summary: profile.summary || '', personality: profile.personality || '', interactionStyle: profile.interactionStyle || '',
    tags: profile.tags || [], facts: (profile.facts || []).map(normalizeFact),
    observedMessageCount: profile.observedMessageCount ?? 0, replyTriggeredCount: profile.replyTriggeredCount ?? 0,
    replyCompletedCount: profile.replyCompletedCount ?? 0, replyFailedCount: profile.replyFailedCount ?? 0,
    lastActivityAt: profile.lastActivityAt ?? 0, lastAnalyzedAt: profile.lastAnalyzedAt ?? 0, updatedAt: profile.updatedAt ?? 0,
  }
}
function displayName(profile: Profile) { return profile.nickname || profile.platformUserId || profile.userId || '未命名用户' }
function initial(profile: Profile) { return displayName(profile).slice(0, 1).toUpperCase() }

async function analyzeAll() {
  analyzingAll.value = true
  try {
    const result = await api.analyzeAllMemoryProfiles()
    toast.success(`批量分析完成：成功 ${result.analyzed}，跳过 ${result.skipped}（证据不足或已停用），失败 ${result.failed}`)
    await load()
  }
  catch { toast.error('批量分析失败') }
  finally { analyzingAll.value = false }
}
async function load() {
  loading.value = true
  error.value = ''
  try { const page = await api.memoryProfiles(pager.page, pager.size); rows.value = (page.records || []).map(normalizeProfile); pager.total = page.total || 0 }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '加载记忆画像失败'; toast.error(error.value) }
  finally { loading.value = false }
}
async function openReview(row: Profile) {
  if (busy.value) return
  detailLoading.value = true
  error.value = ''
  try {
    selected.value = normalizeProfile(await api.memoryProfile(row.id))
    draft.value = { ...selected.value, tags: [...selected.value.tags], facts: [...selected.value.facts] }
    editableFacts.value = selected.value.facts.filter(fact => fact.key !== SYSTEM_FACT_KEY).map(normalizeFact)
    tagInput.value = ''
    view.value = 'review'
  }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '加载画像详情失败'; toast.error(error.value) }
  finally { detailLoading.value = false }
}
function backToList() { view.value = 'list'; selected.value = null; draft.value = null; error.value = '' }

function addTag() {
  if (!draft.value) return
  const value = tagInput.value.trim().replace(/,$/, '')
  if (!value) return
  if (draft.value.tags.includes(value)) { toast.warning('标签已存在'); return }
  if (draft.value.tags.length >= MAX_TAGS) { toast.warning(`标签最多 ${MAX_TAGS} 个`); return }
  draft.value.tags.push(value)
  tagInput.value = ''
}
function removeTag(tag: string) { if (draft.value) draft.value.tags = draft.value.tags.filter(item => item !== tag) }
function onTagKeydown(event: KeyboardEvent) { if (!event.isComposing && (event.key === 'Enter' || event.key === ',')) { event.preventDefault(); addTag() } }

async function saveProfile() {
  if (!draft.value || busy.value) return
  const facts = editableFacts.value.map(fact => ({ ...fact, value: (fact.value || '').trim() }))
  if (facts.some(fact => !fact.value)) { toast.error('事实内容不能为空'); return }
  try {
    saving.value = true
    await api.saveMemoryProfile({ id: draft.value.id, enabled: draft.value.enabled, summary: draft.value.summary, tags: draft.value.tags, facts })
    toast.success('画像已保存')
    await load()
    backToList()
  }
  catch { toast.error('保存画像失败，请检查摘要、标签和事实内容') }
  finally { saving.value = false }
}
async function analyze() {
  if (!selected.value || busy.value) return
  analyzing.value = true
  try {
    selected.value = normalizeProfile(await api.analyzeMemoryProfile(selected.value.id))
    draft.value = { ...selected.value, tags: [...selected.value.tags], facts: [...selected.value.facts] }
    editableFacts.value = selected.value.facts.filter(fact => fact.key !== SYSTEM_FACT_KEY).map(normalizeFact)
    toast.success('AI 分析完成，请审阅后保存')
  }
  catch { toast.error('画像分析失败：该用户可能暂无可分析的发言证据，或 AI 服务不可用') }
  finally { analyzing.value = false }
}
async function toggle(row: Profile) {
  if (busy.value) return
  saving.value = true
  try {
    const saved = await api.setMemoryProfileEnabled(row.id, !row.enabled)
    if (selected.value?.id === row.id) selected.value.enabled = saved.enabled ?? !row.enabled
    if (draft.value?.id === row.id) draft.value.enabled = saved.enabled ?? !row.enabled
    toast.success(saved.enabled === false ? '画像已停用' : '画像已启用')
    await load()
  }
  catch { toast.error('更新画像状态失败') }
  finally { saving.value = false }
}
function remove(row: Profile) {
  modal.confirm({
    title: '删除记忆画像',
    content: `确认删除 ${displayName(row)} 的画像？发言证据将一并清除，此操作不可恢复。`,
    onConfirm: async () => {
      try { await api.deleteMemoryProfile(row.id); toast.success('画像已删除'); if (rows.value.length === 1 && pager.page > 1) pager.page--; if (view.value === 'review') backToList(); await load() }
      catch { toast.error('删除画像失败') }
    },
  })
}
onMounted(load)
</script>

<template>
  <section class="mp">
    <template v-if="view === 'list'">
      <YdPageHeader title="记忆画像管理" description="维护每位用户的画像内容：摘要、标签与事实档案。">
        <YdButton variant="outline" :loading="analyzingAll" @click="analyzeAll">一键分析全部</YdButton>
        <YdButton variant="outline" :loading="loading" @click="load">刷新</YdButton>
      </YdPageHeader>
      <YdPageMain>
        <YdAlert v-if="error" variant="destructive" title="画像读取未完成" :description="error" class="mb-3" />
        <YdLoading v-if="detailLoading" text="正在读取画像详情" />
        <YdLoadingOverlay :loading="loading || saving || analyzingAll">
          <YdResponsiveEnhancedTable row-key="id" :columns="columns" :data="rows" :actions="rowActions" empty-text="暂无记忆画像">
            <template #card="{ row }">
              <YdCard class="mp-mobile-card">
                <div class="mp-mobile-identity">
                  <YdAvatar :src="row.avatar || ''" :fallback="initial(row)" class="mp-avatar" />
                  <div class="mp-card-title"><strong>{{ displayName(row) }}</strong><span class="mp-sub">消息身份 {{ row.platformUserId || '—' }}</span></div>
                </div>
                <div class="mp-table-summary">
                  <p>{{ row.summary || row.personality || '暂无画像内容，可审阅后生成或维护。' }}</p>
                  <div v-if="row.tags.length" class="mp-tags"><YdTag v-for="tag in row.tags.slice(0, 4)" :key="tag" variant="secondary">{{ tag }}</YdTag></div>
                  <span class="mp-sub">事实 {{ row.facts.filter(fact => fact.key !== SYSTEM_FACT_KEY).length }} · 观察 {{ row.observedMessageCount }} · 完成率 {{ formatPercent(row.replyCompletedCount, row.replyTriggeredCount) }}</span>
                </div>
                <div class="mp-mobile-status"><YdTag :variant="row.enabled ? 'default' : 'secondary'">{{ row.enabled ? '已启用' : '已停用' }}</YdTag><span class="mp-sub">最后活动 {{ formatDateTime(row.lastActivityAt) }}</span></div>
                <div class="mp-mobile-actions">
                  <YdButton variant="outline" :disabled="busy" @click="openReview(row)">审阅画像</YdButton>
                  <YdButton variant="outline" :disabled="busy" @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</YdButton>
                  <YdButton variant="destructive" :disabled="busy" @click="remove(row)">删除</YdButton>
                </div>
              </YdCard>
            </template>
            <template #cell-identity="{ row }">
              <div class="mp-identity">
                <YdAvatar :src="row.original.avatar || ''" :fallback="initial(row.original)" class="mp-avatar" />
                <div class="mp-card-title"><strong>{{ displayName(row.original) }}</strong><span class="mp-sub">消息身份 {{ row.original.platformUserId || '—' }}</span></div>
              </div>
            </template>
            <template #cell-summary="{ row }">
              <div class="mp-table-summary">
                <p>{{ row.original.personality || row.original.summary || '暂无画像内容，可审阅后生成或维护。' }}</p>
                <div v-if="row.original.tags.length" class="mp-tags"><YdTag v-for="tag in row.original.tags.slice(0, 4)" :key="tag" variant="secondary">{{ tag }}</YdTag></div>
                <span class="mp-sub">事实 {{ row.original.facts.filter(fact => fact.key !== SYSTEM_FACT_KEY).length }} · 观察 {{ row.original.observedMessageCount }} · 完成率 {{ formatPercent(row.original.replyCompletedCount, row.original.replyTriggeredCount) }}</span>
              </div>
            </template>
            <template #cell-enabled="{ row }"><YdTag :variant="row.original.enabled ? 'default' : 'secondary'">{{ row.original.enabled ? '已启用' : '已停用' }}</YdTag></template>
            <template #cell-activity="{ row }">{{ formatDateTime(row.original.lastActivityAt) }}</template>
          </YdResponsiveEnhancedTable>
        </YdLoadingOverlay>
        <YdPagination v-model:page="pager.page" v-model:size="pager.size" :total="pager.total" class="mt-3" @page-change="load" @size-change="load" />
      </YdPageMain>
    </template>

    <template v-else-if="draft && selected">
      <YdPageHeader :title="`${displayName(selected)} 的画像审阅`" description="人工审阅与维护画像内容；AI 生成的内容需确认后再保存。">
        <div class="mp-head-actions">
          <YdButton variant="outline" :disabled="busy" @click="backToList">返回列表</YdButton>
          <YdButton variant="outline" :loading="analyzing" :disabled="saving" @click="analyze">AI 重新分析</YdButton>
          <YdButton :loading="saving" :disabled="analyzing || detailLoading" @click="saveProfile">保存画像</YdButton>
        </div>
      </YdPageHeader>
      <YdPageMain>
        <YdLoadingOverlay :loading="saving || analyzing"><div class="mp-review">
          <aside class="mp-side">
            <div class="mp-side-head">
              <YdAvatar :src="selected.avatar || ''" :fallback="initial(selected)" class="mp-avatar large" />
              <strong>{{ displayName(selected) }}</strong>
              <YdTag :variant="selected.enabled ? 'default' : 'secondary'">{{ selected.enabled ? '已启用' : '已停用' }}</YdTag>
            </div>
            <dl class="mp-info">
              <div><dt>消息身份</dt><dd>{{ selected.platformUserId || '—' }}</dd></div>
              <div><dt>群聊范围</dt><dd>{{ selected.channelId || '—' }}</dd></div>
              <div><dt>观察消息</dt><dd>{{ selected.observedMessageCount }}</dd></div>
              <div><dt>回复触发 / 完成 / 失败</dt><dd>{{ selected.replyTriggeredCount }} / {{ selected.replyCompletedCount }} / {{ selected.replyFailedCount }}</dd></div>
              <div><dt>回复完成率</dt><dd>{{ formatPercent(selected.replyCompletedCount, selected.replyTriggeredCount) }}</dd></div>
              <div><dt>最后活动</dt><dd>{{ formatDateTime(selected.lastActivityAt) }}</dd></div>
              <div><dt>上次 AI 分析</dt><dd>{{ formatDateTime(selected.lastAnalyzedAt) }}</dd></div>
            </dl>
            <div class="mp-side-actions">
              <YdButton size="sm" variant="outline" @click="toggle(selected)">{{ selected.enabled ? '停用画像' : '启用画像' }}</YdButton>
              <YdButton size="sm" variant="destructive" @click="remove(selected)">删除画像</YdButton>
            </div>
          </aside>

          <div class="mp-form">
            <section v-if="selected.personality || selected.interactionStyle" class="mp-panel ai">
              <h3>AI 分析结果</h3>
              <div v-if="selected.personality" class="mp-ai-block"><h4>人格画像</h4><p>{{ selected.personality }}</p></div>
              <div v-if="selected.interactionStyle" class="mp-ai-block"><h4>互动风格</h4><p>{{ selected.interactionStyle }}</p></div>
              <p class="mp-hint">AI 分析仅供参考，保存的画像内容以下方编辑区为准。</p>
            </section>

            <section class="mp-panel">
              <h3>人工摘要</h3>
              <YdTextarea v-model="draft.summary" placeholder="人工审阅后的用户摘要，将用于 AI 上下文。" maxlength="1000" />
            </section>

            <section class="mp-panel">
              <h3>标签 <span class="mp-hint">最多 {{ MAX_TAGS }} 个，回车添加</span></h3>
              <div class="mp-tag-editor">
                <YdTag v-for="tag in draft.tags" :key="tag" variant="secondary" closable @close="removeTag(tag)">{{ tag }}</YdTag>
                <YdInput v-model="tagInput" class="mp-tag-input" placeholder="输入标签后回车" @keydown="onTagKeydown" @blur="addTag" />
              </div>
            </section>

            <section class="mp-panel">
              <h3>事实档案 <span class="mp-hint">结构化维护；勾选“已批准”后才会作为可信事实使用</span></h3>
              <FactsEditor v-model="editableFacts" />
            </section>

            <section v-if="systemFacts.length" class="mp-panel readonly">
              <h3>系统记录 <span class="mp-hint">由插件自动维护，只读</span></h3>
              <div v-for="(fact, index) in systemFacts" :key="index" class="mp-system-fact">
                <p>{{ fact.value }}</p>
                <span>{{ formatDateTime(fact.updatedAt) }}</span>
              </div>
            </section>

          </div>
        </div></YdLoadingOverlay>
      </YdPageMain>
    </template>
  </section>
</template>

