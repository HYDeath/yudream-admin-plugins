<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { ActionMenuItem, TableColumn } from '@yudream/components'
import type { Option } from '../types'
import type { TriggerTraceFilters, TriggerTraceSummary } from '../api/trigger-trace-api'
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { YdAlert, YdButton, YdDatePicker, YdFilterSelect, YdInput, YdListToolbar, YdLoadingOverlay, YdPagination, YdResponsiveEnhancedTable, YdResult, YdSwitch, YdTablePageLayout, YdTag } from '@yudream/components'
import { createAiChatbotApi } from '../api/ai-chatbot-api'
import { createTriggerTraceApi, modeLabel, modeOptions, outcomeLabel, outcomeOptions, outcomeVariant, reasonLabel } from '../api/trigger-trace-api'
import { formatDateTime } from '../utils/format'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createTriggerTraceApi(props.sdk), catalog = createAiChatbotApi(props.sdk), router = useRouter()
const filters = reactive({ connectionId: '', channelId: '', mode: '', outcome: '', query: '' })
const from = ref<string | number>(), to = ref<string | number>()
const applied = ref<TriggerTraceFilters>({ ...filters })
const connections = ref<Option[]>([]), groups = ref<Option[]>([])
const connectionOptions = computed(() => [{ label: '全部机器人连接', value: '' }, ...connections.value.map(row => ({ label: row.name, value: row.id }))])
const groupOptions = computed(() => [{ label: '全部群聊', value: '' }, ...groups.value.map(row => ({ label: `${row.name}（${row.id}）`, value: row.id }))])
const rows = ref<TriggerTraceSummary[]>([]), loading = ref(false), error = ref(''), catalogError = ref('')
const autoUpdate = ref(true), filtersOpen = ref(true)
const pager = reactive({ page: 1, size: 20, total: 0 })
const retention = ref('最近 7 天，最多 2000 条')
let disposed = false, listRequest = 0, groupRequest = 0
let timer: ReturnType<typeof setTimeout> | undefined
const columns: TableColumn<TriggerTraceSummary>[] = [
  { accessorKey: 'preview', header: '触发消息', minWidth: 240, fixed: 'left' },
  { accessorKey: 'channelId', header: '机器人 / 群聊', minWidth: 200 },
  { accessorKey: 'outcome', header: '结果与原因', minWidth: 230 },
  { accessorKey: 'mode', header: '模式', minWidth: 110 },
  { accessorKey: 'startedAt', header: '开始时间 / 耗时', minWidth: 170 },
]
const actions: ActionMenuItem<TriggerTraceSummary>[] = [{ label: '查看触发详情', icon: 'i-ri:route-line', onClick: row => router.push({ path: '/platform/plugins/ai-chatbot/admin/trigger-trace', query: { id: row.id } }) }]
const emptyText = computed(() => Object.values(applied.value).some(Boolean) ? '没有符合筛选条件的触发记录，请调整条件。' : '尚无触发记录。升级后收到的群聊消息批次会显示在这里；历史轮次无法补录。')
const name = (values: Option[], id: string) => values.find(row => row.id === id)?.name || id
const message = (cause: unknown) => cause instanceof Error ? cause.message : '请求失败，请稍后重试'
function schedule() {
  if (timer) clearTimeout(timer)
  if (!disposed && autoUpdate.value) timer = setTimeout(() => {
    if (document.visibilityState === 'visible') void load(true)
    else schedule()
  }, 5000)
}
async function load(quiet = false) {
  const request = ++listRequest
  if (!quiet) loading.value = true
  try {
    const result = await api.page(applied.value, pager.page, pager.size)
    if (request !== listRequest || disposed) return
    rows.value = result.items; pager.total = result.total; error.value = ''
    retention.value = `最近 ${result.retentionDays} 天，最多 ${result.maxRecords} 条`
    if (pager.page > 1 && !rows.value.length) { pager.page = Math.max(1, Math.ceil(pager.total / pager.size)); void load(); return }
  } catch (cause) { if (request === listRequest && !disposed) error.value = message(cause) }
  finally { if (request === listRequest && !disposed) { loading.value = false; schedule() } }
}
function search() {
  if (from.value != null && to.value != null && Number(from.value) > Number(to.value)) { error.value = '开始时间不能晚于结束时间'; return }
  applied.value = { ...filters, from: from.value == null ? undefined : String(from.value), to: to.value == null ? undefined : String(to.value) }
  pager.page = 1; void load()
}
function reset() { Object.assign(filters, { connectionId: '', channelId: '', mode: '', outcome: '', query: '' }); from.value = undefined; to.value = undefined; search() }
async function loadCatalog() {
  try {
    const values = await catalog.connections()
    if (!disposed) { connections.value = values; catalogError.value = ''; await loadGroups(filters.connectionId) }
  }
  catch (cause) { if (!disposed) catalogError.value = message(cause) }
}
async function loadGroups(value: string) {
  const request = ++groupRequest; filters.channelId = ''; groups.value = []
  if (!value) return
  try { const values = await catalog.groups(value); if (request === groupRequest && !disposed) { groups.value = values; catalogError.value = '' } }
  catch (cause) { if (request === groupRequest && !disposed) catalogError.value = message(cause) }
}
watch(() => filters.connectionId, loadGroups)
watch(autoUpdate, schedule)
onMounted(() => { filtersOpen.value = !window.matchMedia('(max-width: 768px)').matches; void loadCatalog(); void load() })
onUnmounted(() => { disposed = true; listRequest++; groupRequest++; if (timer) clearTimeout(timer) })
</script>

<template>
  <YdTablePageLayout title="群聊触发记录" :show-search="false" class="trigger-traces-page">
    <template #actions>
      <YdListToolbar class="trigger-traces-toolbar">
        <template #title><div class="flex flex-wrap items-center gap-2"><span>触发记录 · {{ pager.total }}</span><YdButton size="sm" variant="ghost" :aria-expanded="filtersOpen" @click="filtersOpen = !filtersOpen">{{ filtersOpen ? '收起筛选' : '展开筛选' }}</YdButton></div></template>
        <template #views><label class="flex items-center gap-2 text-sm"><YdSwitch v-model="autoUpdate" aria-label="每五秒自动更新记录" />自动更新</label></template>
        <template #search><YdInput v-if="filtersOpen" v-model="filters.query" clearable aria-label="搜索触发消息或追踪 ID" placeholder="消息摘要 / 追踪 ID" @keydown.enter="search" /></template>
        <template #filters>
          <template v-if="filtersOpen">
            <YdFilterSelect v-model="filters.connectionId" :width="'100%'" :min-width="0" :options="connectionOptions" aria-label="筛选机器人连接" />
            <YdFilterSelect v-model="filters.channelId" :width="'100%'" :min-width="0" :options="groupOptions" :disabled="!filters.connectionId" aria-label="筛选群聊" />
            <YdFilterSelect v-model="filters.outcome" :width="'100%'" :min-width="0" :options="[{ label: '全部结果', value: '' }, ...outcomeOptions]" aria-label="筛选轮次结果" />
            <YdFilterSelect v-model="filters.mode" :width="'100%'" :min-width="0" :options="[{ label: '全部模式', value: '' }, ...modeOptions]" aria-label="筛选触发模式" />
            <YdDatePicker v-model="from" show-time value-format="timestamp" placeholder="开始时间" aria-label="筛选开始时间" />
            <YdDatePicker v-model="to" show-time value-format="timestamp" placeholder="结束时间" aria-label="筛选结束时间" />
          </template>
        </template>
        <template #actions><template v-if="filtersOpen"><YdButton variant="outline" @click="reset">重置</YdButton><YdButton :loading="loading" @click="search">筛选</YdButton></template></template>
      </YdListToolbar>
    </template>
    <template #table>
      <div class="flex min-h-0 flex-col">
        <p class="border-b px-4 py-3 text-xs text-muted-foreground">{{ retention }}。每次合并判断一条记录；可查看静默、策略拦截、判断失败及发送结果。自动更新每 5 秒一次。</p>
        <YdAlert v-if="catalogError" title="连接或群目录读取失败" :description="catalogError" class="m-3"><YdButton size="sm" variant="outline" @click="loadCatalog">重试目录</YdButton></YdAlert>
        <YdResult v-if="error && !rows.length" status="error" title="触发记录读取失败" :description="error"><template #extra><YdButton @click="load()">重试</YdButton></template></YdResult>
        <template v-else>
          <YdAlert v-if="error" variant="destructive" title="自动更新失败，当前显示上次结果" :description="error" class="m-3" />
          <YdLoadingOverlay :loading="loading" class="min-h-0 flex-1">
            <YdResponsiveEnhancedTable :columns="columns" :data="rows" :actions="actions" row-key="id" column-visibility :empty-text="emptyText">
              <template #cell-preview="{ row }"><p class="line-clamp-3 whitespace-pre-wrap break-words font-medium">{{ row.original.preview || '[图片消息]' }}</p><p class="mt-1 text-xs text-muted-foreground">合并 {{ row.original.batchSize }} 条 · 已发 {{ row.original.sentMessages }} 条</p></template>
              <template #cell-channelId="{ row }"><p class="break-all text-sm">{{ name(connections, row.original.connectionId) }}</p><p class="break-all text-xs text-muted-foreground">{{ row.original.connectionId === filters.connectionId ? name(groups, row.original.channelId) : row.original.channelId }}</p></template>
              <template #cell-outcome="{ row }"><YdTag :variant="outcomeVariant(row.original.outcome)">{{ outcomeLabel(row.original.outcome) }}</YdTag><p class="mt-1 text-sm">{{ reasonLabel(row.original.reason) }}</p><p v-if="row.original.error" class="line-clamp-2 break-words text-xs text-muted-foreground">{{ row.original.error }}</p></template>
              <template #cell-mode="{ row }">{{ modeLabel(row.original.mode) }}</template>
              <template #cell-startedAt="{ row }"><p>{{ formatDateTime(row.original.startedAt) }}</p><p class="text-xs text-muted-foreground">{{ (Number(row.original.durationMillis) / 1000).toFixed(1) }} 秒</p></template>
            </YdResponsiveEnhancedTable>
          </YdLoadingOverlay>
        </template>
      </div>
    </template>
    <template #footer><YdPagination v-model:page="pager.page" v-model:size="pager.size" :total="pager.total" @page-change="load()" @size-change="pager.page = 1; load()" /></template>
  </YdTablePageLayout>
</template>

<style scoped>
.trigger-traces-page :deep(.yd-table-page-layout__toolbar) { align-items: stretch; }
.trigger-traces-page :deep(.yd-table-page-layout__actions) { width: 100%; min-width: 0; }
.trigger-traces-toolbar { flex: 1; min-width: 0; }
</style>
