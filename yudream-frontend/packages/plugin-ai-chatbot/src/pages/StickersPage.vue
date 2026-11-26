<script setup lang="ts">
import type { ActionMenuItem, TableColumn } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Option, Sticker, StickerFilters, StickerUpload } from '../types'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { YdAlert, YdButton, YdFilePicker, YdFilterSelect, YdForm, YdFormItem, YdInput, YdInputTag, YdListToolbar, YdLoadingOverlay, YdModal, YdPagination, YdResponsiveEnhancedTable, YdSelect, YdSwitch, YdTablePageLayout, YdTag, YdTextarea, useYdModal, useYdToast } from '@yudream/components'
import { createAiChatbotApi } from '../api/ai-chatbot-api'
import StickerPreview from '../components/StickerPreview.vue'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAiChatbotApi(props.sdk)
const toast = useYdToast(), modal = useYdModal()
const rows = ref<Sticker[]>([]), connections = ref<Option[]>([]), groups = ref<Option[]>([])
const loading = ref(false), saving = ref(false), groupsLoading = ref(false), error = ref(''), previewError = ref(''), previewLoading = ref(false)
const pager = reactive({ page: 1, size: 12, total: 0 })
const filters = reactive<StickerFilters>({ query: '', source: '', status: '' })
const applied = reactive<StickerFilters>({ ...filters })
const open = ref(false), editing = ref<Sticker | null>(null), scope = ref<'shared' | 'group'>('shared')
const file = ref<File | null>(null), previewUrl = ref(''), visionEnabled = ref(false)
const draft = reactive<StickerUpload>({ name: '', description: '', tags: [], connectionId: '', channelId: '', recognize: false, enabled: true })
const connectionOptions = computed(() => connections.value.map(value => ({ label: value.name, value: value.id })))
const groupOptions = computed(() => groups.value.map(value => ({ label: `${value.name}（${value.id}）`, value: value.id })))
const sourceOptions = [{ label: '全部来源', value: '' }, { label: '管理员上传', value: 'UPLOAD' }, { label: '群内收集', value: 'COLLECTED' }]
const statusOptions = [{ label: '全部状态', value: '' }, { label: '已启用', value: 'enabled' }, { label: '已停用', value: 'disabled' }]
const columns: TableColumn<Sticker>[] = [
  { accessorKey: 'name', header: '表情包', minWidth: 180, fixed: 'left' },
  { id: 'preview', header: '预览', width: 128 },
  { accessorKey: 'description', header: '识别描述与标签', minWidth: 230 },
  { accessorKey: 'source', header: '来源与范围', minWidth: 150 },
  { accessorKey: 'enabled', header: '状态', width: 140 },
]
const actions: ActionMenuItem<Sticker>[] = [
  { label: '查看与编辑', icon: 'i-ri:edit-line', disabled: () => saving.value, onClick: row => edit(row) },
  { label: row => row.enabled ? '停用' : '启用', icon: 'i-ri:checkbox-circle-line', disabled: () => saving.value, onClick: row => toggle(row) },
  { label: '删除', icon: 'i-ri:delete-bin-line', danger: true, disabled: () => saving.value, onClick: row => remove(row) },
]
let previewRequest = 0, listRequest = 0
function releasePreview() { previewRequest++; if (previewUrl.value) URL.revokeObjectURL(previewUrl.value); previewUrl.value = ''; previewError.value = ''; previewLoading.value = false }
async function load() {
  const request = ++listRequest
  loading.value = true; error.value = ''
  try { const result = await api.stickers({ ...applied }, pager.page, pager.size); if (request === listRequest) { rows.value = result.items; pager.total = result.total } }
  catch (cause) { if (request === listRequest) error.value = cause instanceof Error ? cause.message : '读取表情包失败' }
  finally { if (request === listRequest) loading.value = false }
}
function search() { Object.assign(applied, filters); pager.page = 1; load() }
function reset() { Object.assign(filters, { query: '', source: '', status: '' }); search() }
function create() {
  editing.value = null; file.value = null; scope.value = 'shared'; releasePreview()
  Object.assign(draft, { name: '', description: '', tags: [], connectionId: '', channelId: '', recognize: false, enabled: true })
  open.value = true
}
async function edit(row: Sticker) {
  editing.value = row; file.value = null; releasePreview()
  Object.assign(draft, { name: row.name, description: row.description, tags: [...row.tags], connectionId: row.connectionId, channelId: row.channelId, recognize: false, enabled: row.enabled })
  open.value = true; previewLoading.value = true
  const request = ++previewRequest
  try { const response = await api.stickerContent(row.id); if (request === previewRequest && open.value) previewUrl.value = URL.createObjectURL(response.data) }
  catch (cause) { if (request === previewRequest) previewError.value = cause instanceof Error ? cause.message : '预览读取失败' }
  finally { if (request === previewRequest) previewLoading.value = false }
}
function select(files: File[]) {
  const selected = files[0]
  if (!selected) return
  if (selected.size > 8 * 1024 * 1024) { toast.error('图片不能超过 8 MiB'); return }
  releasePreview(); file.value = selected; previewUrl.value = URL.createObjectURL(selected)
  if (!draft.name) draft.name = selected.name.replace(/\.[^.]+$/, '').slice(0, 120)
}
async function loadGroups() {
  if (editing.value) return
  draft.channelId = ''; groups.value = []
  if (!draft.connectionId) return
  const connectionId = draft.connectionId
  groupsLoading.value = true
  try { const values = await api.groups(connectionId); if (draft.connectionId === connectionId) groups.value = values }
  catch (cause) { toast.error(cause instanceof Error ? cause.message : '读取群聊失败') }
  finally { if (draft.connectionId === connectionId) groupsLoading.value = false }
}
async function save() {
  if (saving.value) return
  if (!draft.name.trim()) { toast.error('请填写表情包名称'); return }
  if (!editing.value && !file.value) { toast.error('请选择图片'); return }
  if (!editing.value && scope.value === 'group' && (!draft.connectionId || !draft.channelId)) { toast.error('请选择连接和群聊'); return }
  saving.value = true
  try {
    if (editing.value) await api.updateSticker({ id: editing.value.id, name: draft.name, description: draft.description, tags: [...draft.tags], enabled: draft.enabled })
    else if (file.value) await api.uploadSticker(file.value, { ...draft, tags: [...draft.tags], connectionId: scope.value === 'group' ? draft.connectionId : '', channelId: scope.value === 'group' ? draft.channelId : '' })
    toast.success(editing.value ? '表情包已更新' : '表情包已入库'); open.value = false; pager.page = 1; await load()
  }
  catch (cause) { toast.error(cause instanceof Error ? cause.message : '保存失败') }
  finally { saving.value = false }
}
async function toggle(row: Sticker) {
  saving.value = true
  try { await api.updateSticker({ ...row, enabled: !row.enabled }); toast.success(row.enabled ? '已停用' : '已启用'); await load() }
  catch (cause) { toast.error(cause instanceof Error ? cause.message : '更新失败') }
  finally { saving.value = false }
}
function remove(row: Sticker) {
  modal.confirm({ title: '删除表情包', content: `确认删除「${row.name}」及其原始图片？`, onConfirm: async () => {
    saving.value = true
    try { await api.deleteSticker(row.id); if (rows.value.length === 1 && pager.page > 1) pager.page--; toast.success('已删除'); await load() }
    catch (cause) { toast.error(cause instanceof Error ? cause.message : '删除失败') }
    finally { saving.value = false }
  } })
}
watch(() => draft.connectionId, loadGroups)
watch(open, value => { if (!value) { releasePreview(); file.value = null; editing.value = null } })
watch(() => [pager.page, pager.size], load)
onMounted(async () => {
  await load()
  try { const [options, settings] = await Promise.all([api.connections(), api.mediaSettings()]); connections.value = options; visionEnabled.value = settings.visionEnabled }
  catch (cause) { toast.error(cause instanceof Error ? cause.message : '读取上传配置失败') }
})
onBeforeUnmount(() => { releasePreview(); listRequest++ })
</script>

<template>
  <YdTablePageLayout title="机器人表情包库" :search-default-folded="false">
    <template #actions><YdButton @click="create">上传表情包</YdButton></template>
    <template #search>
      <YdListToolbar v-model:keyword="filters.query" placeholder="搜索名称、识别描述或标签" @search="search" @clear="search">
        <template #filters>
          <YdFilterSelect v-model="filters.source" :options="sourceOptions" placeholder="全部来源" />
          <YdFilterSelect v-model="filters.status" :options="statusOptions" placeholder="全部状态" />
        </template>
        <template #actions><YdButton variant="outline" @click="reset">重置</YdButton><YdButton :loading="loading" @click="search">筛选</YdButton></template>
      </YdListToolbar>
    </template>
    <template #table>
      <div class="sticker-table-content">
      <YdAlert title="低风险表情自动入库" description="群内收到的图片和 GIF 会结合当前文字与最近聊天自动筛选；低风险表情自动入库启用，高风险、非表情或判断不确定时舍弃，无需人工审核。收集内容仅在来源群使用，相同图片去重，GIF 保留动画。管理员仍可编辑、停用或删除。" class="mb-3" />
      <YdAlert v-if="error" variant="destructive" title="读取失败" :description="error" class="mb-3"><YdButton variant="outline" @click="load">重试</YdButton></YdAlert>
      <div class="sticker-table-body"><YdLoadingOverlay :loading="loading">
        <YdResponsiveEnhancedTable :columns="columns" :data="rows" :actions="actions" row-key="id" column-visibility empty-text="没有匹配的表情包，可上传图片或在群聊配置开启自动收集。">
          <template #cell-name="{ row }"><p class="font-medium">{{ row.original.name }}</p><p class="text-xs text-muted-foreground">{{ row.original.contentType }} · {{ (row.original.byteSize / 1024).toFixed(0) }} KiB · {{ row.original.frameCount }} 帧</p></template>
          <template #cell-preview="{ row }"><StickerPreview :key="row.original.id" :sdk="sdk" :sticker="row.original" /></template>
          <template #cell-description="{ row }"><p class="line-clamp-3 whitespace-pre-wrap break-words text-sm">{{ row.original.description || '暂无描述' }}</p><p v-if="row.original.riskLevel === 'LOW'" class="mt-1 text-xs text-muted-foreground">自动筛选：低风险 · {{ row.original.riskReason }}</p><div class="mt-1 flex flex-wrap gap-1"><YdTag v-for="tag in row.original.tags" :key="tag" variant="secondary">{{ tag }}</YdTag></div></template>
          <template #cell-source="{ row }"><p>{{ row.original.source === 'UPLOAD' ? '管理员上传' : '群内收集' }}</p><p class="break-all text-xs text-muted-foreground">{{ row.original.channelId ? `群专用：${row.original.channelId}` : '共享表情包' }}</p></template>
          <template #cell-enabled="{ row }"><YdTag :variant="row.original.enabled ? 'default' : 'secondary'">{{ row.original.enabled ? '已启用' : '已停用' }}</YdTag></template>
        </YdResponsiveEnhancedTable>
      </YdLoadingOverlay></div>
      </div>
    </template>
    <template #footer><YdPagination v-model:page="pager.page" v-model:size="pager.size" :total="pager.total" :sizes="[12, 24, 48]" /></template>
  </YdTablePageLayout>
  <YdModal v-model="open" :title="editing ? '查看与编辑表情包' : '上传表情包'">
    <YdForm :model="draft" layout="vertical" @submit.prevent="save">
      <YdLoadingOverlay :loading="previewLoading"><img v-if="previewUrl" :src="previewUrl" :alt="draft.name || '图片预览'" class="mx-auto mb-4 max-h-60 max-w-full object-contain" /></YdLoadingOverlay>
      <YdAlert v-if="previewError" variant="destructive" title="预览失败" :description="previewError" />
      <YdFilePicker v-if="!editing" accept="image/png,image/jpeg,image/gif,image/bmp" label="选择图片或 GIF" :disabled="saving" @select="select"><template #default="{ open: pick, triggerAttrs, disabled }"><YdButton v-bind="triggerAttrs" variant="outline" :disabled="disabled" @click="pick">{{ file?.name || '选择图片或 GIF（最多 8 MiB）' }}</YdButton></template></YdFilePicker>
      <YdFormItem label="名称" field="name" required><YdInput v-model="draft.name" :maxlength="120" :disabled="saving" /></YdFormItem>
      <YdFormItem label="描述" field="description"><YdTextarea v-model="draft.description" :rows="3" :disabled="saving" placeholder="画面、文字、情绪与适合使用的语境" /></YdFormItem>
      <YdFormItem label="检索标签" field="tags"><YdInputTag v-model="draft.tags" :disabled="saving" placeholder="例如：开心、无语、谢谢" /></YdFormItem>
      <template v-if="!editing">
        <YdFormItem label="使用范围"><YdSelect v-model="scope" :disabled="saving" :options="[{ label: '共享：所有已开启表情回复的群', value: 'shared' }, { label: '指定群专用', value: 'group' }]" /></YdFormItem>
        <div v-if="scope === 'group'" class="grid gap-3 md:grid-cols-2"><YdFormItem label="机器人连接"><YdSelect v-model="draft.connectionId" :options="connectionOptions" :disabled="saving" /></YdFormItem><YdFormItem label="群聊"><YdSelect v-model="draft.channelId" :options="groupOptions" :disabled="saving || groupsLoading || !draft.connectionId" placeholder="选择已发现的群聊" /></YdFormItem></div>
        <YdFormItem label="上传时自动识图" :extra="visionEnabled ? '识别会自动生成描述与标签，GIF 按媒体设置处理。' : '配置并启用媒体设置的视觉模型后可自动识别。'"><YdSwitch v-model="draft.recognize" :disabled="saving || !visionEnabled" aria-label="上传时自动识图" /></YdFormItem>
      </template>
      <p v-if="editing" class="mb-3 text-xs text-muted-foreground">{{ editing.frameCoverage }}</p>
      <YdFormItem label="允许用于回复"><YdSwitch v-model="draft.enabled" :disabled="saving" aria-label="允许用于回复" /></YdFormItem>
    </YdForm>
    <template #footer><YdButton variant="outline" :disabled="saving" @click="open = false">取消</YdButton><YdButton :loading="saving" @click="save">{{ editing ? '保存' : '上传并保存' }}</YdButton></template>
  </YdModal>
</template>

<style scoped>
.sticker-table-content { display: flex; flex-direction: column; min-height: 0; }
.sticker-table-content > :deep(.yd-alert) { flex: 0 0 auto; height: auto; }
.sticker-table-body { flex: 1; min-height: 0; overflow: auto; }
</style>
