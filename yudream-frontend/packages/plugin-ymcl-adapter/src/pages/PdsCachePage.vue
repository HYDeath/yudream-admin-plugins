<script setup lang="ts">
import type { ActionMenuItem, ControlType, SearchConfig, SearchOptionsSource, StatusColumn, TableColumn } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { PdsCacheEntry, PdsCacheStatus, PdsCacheSummary } from '../types'
import {
  YdAlert, YdButton, YdCopyButton, YdDescriptions, YdDrawer, YdDynamicSearchForm,
  YdEmpty, YdIcon, YdLabel, YdLoadingOverlay, YdPagination, YdResponsiveEnhancedTable,
  YdResult, YdSwitch, YdTablePageLayout, useYdToast,
} from '@yudream/components'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { createYmclApi } from '../api/ymcl-api'
import { formatSize, formatTime } from '../composables/ymcl-protocol'
import PdsCacheStatsPanel from '../components/PdsCacheStatsPanel.vue'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createYmclApi(props.sdk)
const router = useRouter()
const toast = useYdToast()
const view = ref<'resources' | 'objects'>('objects')
const searchFolded = ref(true)
const searchDraft = ref<Record<string, string>>({})
const filters = ref<Record<string, string>>({})
const page = ref(1)
const size = ref(20)
const rows = ref<PdsCacheEntry[]>([])
const total = ref(0)
const summary = ref<PdsCacheSummary>()
const loading = ref(false)
const loaded = ref(false)
const error = ref('')
const retrying = ref(false)
const autoRefresh = ref(true)
const detail = ref<PdsCacheEntry>()
const detailOpen = ref(false)
let sequence = 0
let disposed = false
let displayedQuery = ''
let timer: ReturnType<typeof setInterval> | undefined

const labels: Record<PdsCacheStatus, string> = {
  pending: '待处理', resolving: '解析中', syncing: '同步中', ready: '已缓存', failed: '失败', blocked: '受阻',
}
const typeLabels: Record<string, string> = {
  mod: '模组', modpack: '整合包', resourcepack: '材质包', shader: '光影', datapack: '数据包', world: '地图', other: '其他',
}
const views = [{ label: '缓存文件', value: 'objects' }, { label: 'MR / CF 资源', value: 'resources' }]
const statusOptions = computed(() => Object.entries(labels)
  .filter(([key]) => view.value === 'resources' || !['resolving', 'blocked'].includes(key))
  .map(([value, label]) => ({ label, value })))
const optionsSources: SearchOptionsSource[] = [
  { id: 'cacheStatuses', loader: () => statusOptions.value },
  { id: 'resourceProviders', loader: () => [{ label: 'Modrinth', value: 'modrinth' }, { label: 'CurseForge', value: 'curseforge' }] },
  { id: 'resourceTypes', loader: () => Object.entries(typeLabels).map(([value, label]) => ({ label, value })) },
]
const searchConfig = computed<SearchConfig>(() => ({
  fields: [
    { fieldName: 'q', label: view.value === 'resources' ? '资源名称 / 文件' : 'SHA512',
      placeholder: view.value === 'resources' ? '搜索名称、文件名、项目或 SHA512' : '输入 SHA512 完整值或片段',
      controlType: 'TEXT' as ControlType, order: 0, width: '100%', showWhenFolded: true },
    { fieldName: 'status', label: '缓存状态', placeholder: '全部状态', optionsSource: 'cacheStatuses',
      controlType: 'SELECT' as ControlType, order: 1, width: '100%', showWhenFolded: true },
    ...(view.value === 'resources' ? [
      { fieldName: 'provider', label: '资源来源', placeholder: '全部来源', optionsSource: 'resourceProviders',
        controlType: 'SELECT' as ControlType, order: 2, width: '100%', showWhenFolded: false },
      { fieldName: 'type', label: '资源类型', placeholder: '全部类型', optionsSource: 'resourceTypes',
        controlType: 'SELECT' as ControlType, order: 3, width: '100%', showWhenFolded: false },
    ] : []),
  ],
}))
const counts = computed(() => view.value === 'resources' ? summary.value?.resources : summary.value?.objects)
const hasFilters = computed(() => Object.values(filters.value).some(Boolean))
const viewDescription = computed(() => view.value === 'resources'
  ? '仅记录经过 MR / CF 代理的下载；上传整合包产生的记录请查看「缓存文件」。'
  : '整合包、增量与代理下载共用的文件，按 SHA512 去重。')
const query = computed(() => {
  const params = new URLSearchParams({ page: String(page.value), size: String(size.value) })
  if (filters.value.status) params.set('status', filters.value.status)
  if (filters.value.q) params.set('q', filters.value.q)
  if (view.value === 'resources') {
    if (filters.value.provider) params.set('provider', filters.value.provider)
    if (filters.value.type) params.set('type', filters.value.type)
  }
  return params.toString()
})
const queryKey = computed(() => `${view.value}?${query.value}`)
const columns = computed<TableColumn<PdsCacheEntry>[]>(() => [
  { id: 'name', header: view.value === 'resources' ? '资源' : '缓存文件 / SHA512', minWidth: 280, fixed: 'left' },
  ...(view.value === 'resources' ? [{ id: 'provider', header: '来源 / 类型', width: 150 }] : []),
  { id: 'size', header: '大小', width: 110 },
  { accessorKey: 'attempts', header: '尝试次数', width: 100 },
  { accessorKey: 'updatedAt', header: '更新时间', width: 180 },
])
const statusColumn: StatusColumn<PdsCacheEntry> = {
  statusKey: 'status', header: '状态', width: 100,
  statusMap: {
    pending: { label: labels.pending, variant: 'secondary', tone: 'neutral' },
    resolving: { label: labels.resolving, variant: 'secondary', tone: 'info' },
    syncing: { label: labels.syncing, variant: 'secondary', tone: 'info' },
    ready: { label: labels.ready, variant: 'default', tone: 'success' },
    failed: { label: labels.failed, variant: 'destructive', tone: 'danger' },
    blocked: { label: labels.blocked, variant: 'secondary', tone: 'warning' },
  },
}
const errorLabels: Record<string, string> = {
  resource_curseforge_key_missing: '未配置 CurseForge API Key', resource_distribution_disabled: '来源禁止第三方分发',
  source_hash_mismatch: '来源文件校验失败', source_size_mismatch: '来源文件大小不符', object_too_large: '超过单文件大小上限',
  resource_identity_mismatch: '资源身份不匹配', remote_integrity_mismatch: '远端文件校验失败',
  resource_cache_failed: '缓存失败', sync_failed: '同步失败', source_unavailable: '来源暂时不可用',
}
function reason(row: PdsCacheEntry) { return row.error ? errorLabels[row.error] || row.error : '—' }
function rowKey(row: PdsCacheEntry) { return row.id || row.sha512 || '' }
function openDetail(row: PdsCacheEntry) { detail.value = row; detailOpen.value = true }
function canRetry(row: PdsCacheEntry) {
  return Boolean(view.value === 'resources' ? summary.value?.proxyEnabled : summary.value?.enabled)
    && ['failed', 'blocked'].includes(row.status) && !retrying.value
}
const actions = computed<ActionMenuItem<PdsCacheEntry>[]>(() => [
  { label: '查看详情', icon: 'morph:eye', onClick: openDetail },
  { label: '重试缓存', icon: 'morph:refresh-cw', visible: row => ['failed', 'blocked'].includes(row.status),
    disabled: row => !canRetry(row), onClick: retry },
])
const detailItems = computed(() => detail.value ? [
  { label: '状态', value: labels[detail.value.status] },
  { label: '大小', value: fileSize(detail.value) },
  ...(detail.value.filename ? [{ label: '文件名', value: detail.value.filename, valueClass: 'break-all' }] : []),
  ...(detail.value.provider ? [{ label: '来源', value: detail.value.provider === 'modrinth' ? 'Modrinth' : 'CurseForge' }] : []),
  ...(detail.value.type ? [{ label: '类型', value: typeLabels[detail.value.type] || '其他' }] : []),
  ...(detail.value.projectId ? [{ label: '项目 ID', value: detail.value.projectId, valueClass: 'break-all' }] : []),
  ...(detail.value.versionId ? [{ label: '版本 ID', value: detail.value.versionId, valueClass: 'break-all' }] : []),
  { label: '尝试次数', value: detail.value.attempts || 0 },
  { label: '更新时间', value: formatTime(Number(detail.value.updatedAt)) },
  ...(detail.value.categoryPath ? [{ label: '分类目录', value: detail.value.categoryPath, valueClass: 'break-all' }] : []),
] : [])

function fileSize(row: PdsCacheEntry) {
  const bytes = row.size ?? row.expectedSize
  return bytes == null ? '待解析' : bytes === 0 ? '0 B' : formatSize(bytes)
}
function setView(value: string) {
  if (value === 'resources' || value === 'objects') view.value = value
}

async function load() {
  const current = ++sequence
  const key = queryKey.value
  if (key !== displayedQuery) { rows.value = []; total.value = 0; loaded.value = false }
  loading.value = true
  error.value = ''
  try {
    const [nextSummary, result] = await Promise.all([api.pdsCacheSummary(), api.pdsCachePage(view.value, query.value)])
    if (disposed || current !== sequence) return
    summary.value = nextSummary
    const last = Math.max(1, Math.ceil(result.total / size.value))
    if (page.value > last) { page.value = last; return }
    rows.value = result.items
    total.value = result.total
    displayedQuery = key
    loaded.value = true
  }
  catch (e) {
    if (!disposed && current === sequence) error.value = e instanceof Error ? e.message : '缓存信息读取失败'
  }
  finally { if (!disposed && current === sequence) loading.value = false }
}
async function retry(row: PdsCacheEntry) {
  if (!canRetry(row)) return
  const selectedView = view.value
  retrying.value = true
  try {
    await api.retryPdsCache(selectedView, rowKey(row))
    if (disposed) return
    toast.success('已加入缓存队列')
    detailOpen.value = false
    await load()
  }
  catch (e) { if (!disposed) toast.error(e instanceof Error ? e.message : '重试失败') }
  finally { retrying.value = false }
}
function applySearch() {
  const value = (searchDraft.value.q || '').trim()
  if (view.value === 'objects' && value && !/^[a-f0-9]{1,128}$/i.test(value)) {
    toast.error('请输入 SHA512 的完整值或片段')
    void nextTick(() => { searchFolded.value = false })
    return
  }
  const previous = queryKey.value
  filters.value = { ...searchDraft.value, q: value }
  page.value = 1
  if (queryKey.value === previous) void load()
}
function resetSearch() { searchDraft.value = {}; applySearch() }
watch(view, () => {
  searchDraft.value = {}; filters.value = {}; page.value = 1; detailOpen.value = false
}, { flush: 'sync' })
watch(size, () => { page.value = 1 }, { flush: 'sync' })
watch(queryKey, () => { void load() }, { immediate: true })
onMounted(() => {
  timer = setInterval(() => {
    if (autoRefresh.value && !loading.value && !retrying.value && !detailOpen.value && document.visibilityState === 'visible') void load()
  }, 10000)
})
onBeforeUnmount(() => { disposed = true; sequence++; if (timer) clearInterval(timer) })
</script>

<template>
  <div class="h-full min-h-0 min-w-0">
    <YdTablePageLayout
      v-model:search-folded="searchFolded"
      title="PDS 缓存"
      :tabs="views"
      :active-tab="view"
      stats-storage-key="ymcl-adapter:pds-cache"
      @update:active-tab="setView"
    >
      <template #stats>
        <PdsCacheStatsPanel :summary="summary" />
      </template>

      <template #search="{ fold }">
        <YdDynamicSearchForm
          :key="view"
          v-model="searchDraft"
          :config="searchConfig"
          :options-sources="optionsSources"
          :fold="fold"
          @search="applySearch"
          @reset="resetSearch"
        />
      </template>

      <template #tabs>
        <p class="mt-2 text-xs text-muted-foreground">{{ viewDescription }}</p>
      </template>

      <template #actions>
        <div class="mr-2 inline-flex items-center gap-2">
          <YdSwitch id="pds-cache-auto-refresh" v-model="autoRefresh" aria-label="每 10 秒刷新" />
          <YdLabel for="pds-cache-auto-refresh" class="whitespace-nowrap">自动刷新</YdLabel>
        </div>
        <YdButton variant="outline" @click="router.push('/platform/plugins/ymcl-adapter/admin/pds')">
          <YdIcon name="morph:settings-2" />PDS 配置
        </YdButton>
      </template>

      <template #table>
        <div class="flex h-full min-h-0 flex-col gap-3">
          <YdAlert v-if="error && loaded" variant="destructive" title="刷新失败，显示上次结果" :description="error" />
          <YdAlert v-if="summary && !summary.enabled" title="托管已暂停" description="缓存记录会保留，开启 PDS 托管后继续处理队列。" />
          <YdAlert v-else-if="view === 'resources' && summary && !summary.proxyEnabled" title="资源代理已暂停" description="开启资源代理后继续处理 MR / CF 队列。" />
          <YdResult v-if="error && !loaded" status="error" title="缓存信息读取失败" :description="error">
            <template #action><YdButton @click="load">重新加载</YdButton></template>
          </YdResult>
          <YdLoadingOverlay v-else :loading="loading || retrying" class="min-h-0 flex-1">
            <YdEmpty
              v-if="loaded && !rows.length"
              :title="hasFilters ? '没有匹配的缓存记录' : view === 'resources' ? '暂无 MR / CF 代理记录' : '暂无缓存文件'"
              :description="hasFilters ? '请调整搜索条件，或重置后查看全部记录。' : view === 'resources' ? viewDescription : '开启 PDS 托管后，上传整合包或经过代理下载的文件会进入缓存队列。'"
            >
              <YdButton v-if="hasFilters" variant="outline" @click="resetSearch">重置筛选</YdButton>
              <YdButton v-else-if="view === 'resources'" variant="outline" @click="setView('objects')">查看缓存文件</YdButton>
            </YdEmpty>
            <YdResponsiveEnhancedTable
              v-else
              :columns="columns"
              :data="rows"
              :actions="actions"
              :status-column="statusColumn"
              :row-key="rowKey"
              table-root-class="rounded-lg overflow-hidden"
              table-class="min-w-[950px]"
              column-visibility
            >
              <template #cell-name="{ row }">
                <div class="min-w-0 max-w-sm space-y-1">
                  <template v-if="view === 'resources'">
                    <p class="truncate font-medium" :title="row.original.title || row.original.filename">{{ row.original.title || row.original.filename || '待解析资源' }}</p>
                    <p class="truncate text-xs text-muted-foreground" :title="row.original.filename">{{ row.original.filename || '等待解析文件信息' }}</p>
                  </template>
                  <code v-else class="block truncate text-sm" :title="row.original.sha512">{{ row.original.sha512?.slice(0, 24) }}…{{ row.original.sha512?.slice(-8) }}</code>
                  <p v-if="row.original.error" class="truncate text-xs text-muted-foreground" :title="reason(row.original)">{{ reason(row.original) }}</p>
                </div>
              </template>
              <template #cell-provider="{ row }">
                <p>{{ row.original.provider === 'modrinth' ? 'Modrinth' : 'CurseForge' }}</p>
                <p class="text-xs text-muted-foreground">{{ typeLabels[row.original.type || ''] || '待解析' }}</p>
              </template>
              <template #cell-size="{ row }"><span class="tabular-nums">{{ fileSize(row.original) }}</span></template>
              <template #cell-updatedAt="{ row }"><span class="text-sm text-muted-foreground">{{ formatTime(Number(row.original.updatedAt)) }}</span></template>
            </YdResponsiveEnhancedTable>
          </YdLoadingOverlay>
        </div>
      </template>

      <template #footer>
        <div class="space-y-2">
          <YdPagination v-model:page="page" v-model:size="size" :total="total" :sizes="[10, 20, 50, 100]" />
          <div class="flex flex-wrap justify-between gap-x-4 gap-y-1 text-xs text-muted-foreground">
            <span v-if="counts">已缓存 {{ counts.counts.ready }} · 失败 {{ counts.counts.failed }} · 需处理 {{ counts.stopped }}<template v-if="view === 'resources'"> · 受阻 {{ counts.counts.blocked }}<template v-if="counts.queueLimit"> · 队列上限 {{ counts.queueLimit }}</template></template></span>
            <span v-if="summary">更新于 {{ formatTime(Number(summary.generatedAt)) }}<template v-if="autoRefresh"> · 每 10 秒刷新</template></span>
          </div>
        </div>
      </template>
    </YdTablePageLayout>
    <YdDrawer v-model="detailOpen" title="缓存详情" :width="560" :footer="false">
      <div v-if="detail" class="space-y-4">
        <h3 class="break-words font-semibold">{{ detail.title || detail.filename || '缓存文件' }}</h3>
        <YdDescriptions :items="detailItems" :column="1" :label-width="96" size="sm" />
        <div v-if="detail.sha512" class="space-y-2"><p class="text-sm font-medium">SHA512</p><code class="block break-all text-xs">{{ detail.sha512 }}</code><YdCopyButton :text="detail.sha512" label="复制 SHA512" /></div>
        <YdAlert v-if="detail.error" variant="destructive" :title="reason(detail)" :description="detail.error" />
        <p v-if="detail.status === 'failed' && detail.nextAttemptAt && (detail.attempts || 0) < 5" class="text-sm text-muted-foreground">自动重试时间 {{ formatTime(Number(detail.nextAttemptAt)) }}，队列暂停时将在恢复后继续。</p>
        <YdButton v-if="['failed', 'blocked'].includes(detail.status)" :loading="retrying" :disabled="!canRetry(detail)" @click="retry(detail)">重试缓存</YdButton>
      </div>
    </YdDrawer>
  </div>
</template>
