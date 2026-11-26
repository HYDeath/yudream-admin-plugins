<script setup lang="ts">
import { YdLoadingOverlay, YdTablePageLayout } from '@yudream/components'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { YdAlert, YdButton, YdIcon, YdInput, YdModal, YdPagination, YdSelect, YdResponsiveEnhancedTable, useYdModal, useYdToast, type StatusColumn, type TableColumn } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import PlatformSessionsPanel from '../components/PlatformSessionsPanel.vue'
import { createQqbotAutomationApi } from '../api/qqbot-automation-api'
import { formatGroupLabel, type MediaJob, type Option } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createQqbotAutomationApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()

const jobs = ref<MediaJob[]>([])
const page = ref(1)
const size = ref(10)
const total = ref(0)
const loading = ref(false)
const clearing = ref(false)
const error = ref('')
const testOpen = ref(false)
const sessionsOpen = ref(false)
const submittingTest = ref(false)
const connections = ref<Option[]>([])
const groups = ref<Option[]>([])
const testConnectionId = ref('')
const testChannelId = ref('')
const testUrl = ref('')
let disposed = false

function protocolLabel(item: Option) {
  if (item.protocol === 'official') {
    return '官方 QQ'
  }
  if (item.protocol === 'milky') {
    return 'Milky'
  }
  return item.platform || '未知平台'
}
const connectionOptions = computed(() => connections.value.map(item => ({ label: `${item.name}（${protocolLabel(item)}）`, value: item.id })))
const groupOptions = computed(() => groups.value.map(item => ({ label: formatGroupLabel(item), value: item.id })))

const columns: TableColumn<MediaJob>[] = [
  { accessorKey: 'sourceUrl', header: '媒体链接', minWidth: 280, fixed: 'left' },
  { accessorKey: 'connectionId', header: '连接', width: 150 },
  { accessorKey: 'channelId', header: '群聊', width: 150 },
  { id: 'trigger', header: '触发方式', width: 120 },
  { id: 'result', header: '结果', minWidth: 180 },
  { accessorKey: 'createdAt', header: '创建时间', width: 180 },
]

/** 任务状态：语义色胶囊 */
const jobStatusColumn: StatusColumn<MediaJob> = {
  statusKey: 'status',
  header: '状态',
  width: 110,
  statusMap: {
    PENDING: { label: statusLabel('PENDING'), variant: 'default', tone: 'info' },
    RUNNING: { label: statusLabel('RUNNING'), variant: 'default', tone: 'warning' },
    COMPLETED: { label: '已完成', variant: 'default', tone: 'success' },
    QUEUED: { label: '等待中', variant: 'default', tone: 'info' },
    SEND_FAILED: { label: '发送失败', variant: 'destructive', tone: 'danger' },
    CANCELLED: { label: '已取消', variant: 'default', tone: 'neutral' },
    FAILED: { label: statusLabel('FAILED'), variant: 'destructive', tone: 'danger' },
  },
}

function showError(cause: unknown, fallback: string) {
  error.value = responseMessage(cause) || (cause instanceof Error && cause.message ? cause.message : fallback)
  toast.error(error.value)
}

function responseMessage(cause: unknown) {
  if (!cause || typeof cause !== 'object') return ''
  const data = (cause as { response?: { data?: unknown } }).response?.data
  if (typeof data === 'string') return data
  if (!data || typeof data !== 'object') return ''
  const payload = data as { message?: unknown; error?: unknown; data?: { message?: unknown } }
  if (typeof payload.message === 'string') return payload.message
  if (typeof payload.error === 'string') return payload.error
  return typeof payload.data?.message === 'string' ? payload.data.message : ''
}


function statusLabel(status: string) {
  if (status === 'COMPLETED') return '已完成'
  if (status === 'FAILED') return '失败'
  if (status === 'SEND_FAILED') return '发送失败'
  if (status === 'RUNNING') return '处理中'
  if (status === 'PENDING' || status === 'QUEUED') return '等待中'
  if (status === 'CANCELLED') return '已取消'
  return status || '-'
}

function triggerLabel(trigger?: string) {
  if (trigger === 'MANUAL_TEST') return '手动测试'
  if (trigger === 'EVENT') return '群消息触发'
  return trigger || '群消息触发'
}

function formatBytes(value?: number) {
  return value == null ? '-' : (value / 1000000).toFixed(1) + ' MB'
}

function formatTime(value: number | string | null | undefined) {
  const timestamp = typeof value === 'number' ? value : Number(value)
  return Number.isFinite(timestamp) && timestamp > 0
    ? new Date(timestamp).toLocaleString('zh-CN', { hour12: false })
    : '-'
}

async function clearJobs() {
  clearing.value = true
  try {
    const result = await api.clearMediaJobs()
    toast.success(`已删除 ${result.deleted} 条媒体任务`)
    page.value = 1
    await load()
  }
  catch (cause) {
    showError(cause, '删除媒体任务失败')
  }
  finally {
    clearing.value = false
  }
}

function confirmClearJobs() {
  if (!total.value) return
  modal.confirm({
    title: '清空媒体任务',
    content: `确认删除全部 ${total.value} 条媒体任务吗？该操作不可恢复。`,
    onConfirm: () => clearJobs(),
  })
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const result = await api.mediaJobs(page.value, size.value)
    jobs.value = result.records
    total.value = result.total
  }
  catch (cause) {
    showError(cause, '加载媒体任务失败')
  }
  finally {
    loading.value = false
  }
}

async function openTest() {
  testConnectionId.value = ''
  testChannelId.value = ''
  testUrl.value = ''
  groups.value = []
  testOpen.value = true
  if (connections.value.length) return
  try {
    connections.value = await api.connections()
  }
  catch (cause) {
    showError(cause, '加载 QQ 连接失败')
  }
}

async function loadTestGroups() {
  testChannelId.value = ''
  groups.value = []
  const connectionId = testConnectionId.value
  if (!connectionId) return
  try {
    const result = await api.groups(connectionId)
    if (testConnectionId.value === connectionId) groups.value = result
  }
  catch (cause) {
    showError(cause, '加载群聊列表失败')
  }
}

function closeTest() {
  testOpen.value = false
  testConnectionId.value = ''
  testChannelId.value = ''
  testUrl.value = ''
  groups.value = []
}

async function monitorTest(id: string) {
  for (let attempt = 0; attempt < 300 && !disposed; attempt += 1) {
    await new Promise(resolve => window.setTimeout(resolve, 1000))
    if (disposed) return
    try {
      const job = await api.mediaJob(id)
      if (!job || ['QUEUED', 'RUNNING'].includes(job.status)) continue
      await load()
      if (['FAILED', 'SEND_FAILED', 'CANCELLED'].includes(job.status)) {
        toast.error(job.error || '媒体解析失败')
      }
      else if (job.status === 'COMPLETED') {
        toast.success('媒体解析完成')
      }
      return
    }
    catch {
      // The task remains available from the table even if polling is interrupted.
      return
    }
  }
}

async function submitTest() {
  if (!testConnectionId.value || !testChannelId.value || !testUrl.value.trim()) {
    toast.error('请选择连接和群聊，并输入媒体链接')
    return
  }
  submittingTest.value = true
  try {
    const result = await api.startMediaTest({
      connectionId: testConnectionId.value,
      channelId: testChannelId.value,
      sourceUrl: testUrl.value.trim(),
    })
    toast.success('测试任务已创建，解析完成后将发送到所选 QQ 群')
    closeTest()
    page.value = 1
    await load()
    if (!jobs.value.some(item => item.id === result.id)) await load()
    void monitorTest(result.id)
  }
  catch (cause) {
    showError(cause, '创建测试任务失败')
  }
  finally {
    submittingTest.value = false
  }
}

watch([page, size], () => void load())
watch(testConnectionId, () => void loadTestGroups())
onMounted(load)
onBeforeUnmount(() => { disposed = true })
</script>

<template>
  <YdTablePageLayout title="媒体任务" :show-search="false">
    <template #actions>
      <div class="flex flex-wrap gap-2">
        <YdButton variant="outline" @click="sessionsOpen = true">平台登录</YdButton>
        <YdButton variant="destructive" :disabled="!total || clearing" @click="confirmClearJobs">
          <YdIcon name="i-lucide:trash-2" />
          清空任务
        </YdButton>
        <YdButton @click="openTest">
          <YdIcon name="i-lucide:flask-conical" />
          发起测试
        </YdButton>
      </div>
    </template>
    <template #table>
      <div class="media-table-content">
      <YdAlert v-if="error" class="mb-3" variant="destructive" title="操作未完成" :description="error" />
<YdLoadingOverlay :loading="loading"><YdResponsiveEnhancedTable
        
        row-key="id"
        table-root-class="overflow-hidden rounded-lg"
        table-class="min-w-[860px]"
        border
        stripe
        column-visibility
        :status-column="jobStatusColumn"
        :columns="columns"
        :data="jobs"
        empty-text="暂无媒体任务"
      >
        <template #cell-sourceUrl="{ row }">
          <a class="break-all text-primary hover:underline" :href="row.original.sourceUrl" target="_blank" rel="noreferrer">{{ row.original.sourceUrl }}</a>
        </template>
        <template #cell-trigger="{ row }">{{ triggerLabel(row.original.trigger) }}</template>
        <template #cell-result="{ row }">
          <div class="space-y-1">
            <a v-if="row.original.downloadUrl" class="block text-primary hover:underline" :href="row.original.downloadUrl" target="_blank" rel="noreferrer">打开解析结果</a>
            <span v-if="row.original.error" class="block break-all text-sm text-destructive">{{ row.original.error }}</span>
            <span v-if="row.original.commentError" class="block break-all text-sm text-warning">评论未发送：{{ row.original.commentError }}</span>
            <span v-else-if="row.original.commentSent" class="block text-sm text-muted-foreground">评论图片已发送 · {{ row.original.commentCount }} 条评论</span>
            <span v-else-if="row.original.commentCount === 0" class="block text-sm text-muted-foreground">暂无可见文字评论</span>
            <span v-if="row.original.note" class="block text-sm">{{ row.original.note }}</span>
            <span v-if="row.original.originalBytes" class="block text-sm text-muted-foreground">{{ formatBytes(row.original.originalBytes) }} → {{ formatBytes(row.original.deliveredBytes) }} · {{ row.original.deliveryType === 'FILE' ? '文件' : row.original.deliveryType === 'VIDEO' ? '视频' : '图片' }}</span>
            <span v-if="!row.original.note && !row.original.downloadUrl && !row.original.error" class="text-sm text-muted-foreground">-</span>
          </div>
        </template>
        <template #cell-createdAt="{ row }">{{ formatTime(row.original.createdAt) }}</template>
</YdResponsiveEnhancedTable></YdLoadingOverlay>
      </div>
    </template>
    <template #footer>
      <YdPagination v-model:page="page" v-model:size="size" :total="total" />
    </template>
  </YdTablePageLayout>

  <PlatformSessionsPanel v-model="sessionsOpen" :sdk="sdk" />

  <YdModal
      v-model="testOpen"
      title="发起媒体解析测试"
      description="测试会解析链接，并将解析出的媒体文件发送到所选 QQ 群。"
      :show-cancel-button="true"
      cancel-button-text="取消"
      confirm-button-text="开始测试"
      :confirm-button-loading="submittingTest"
      :confirm-button-disabled="!testConnectionId || !testChannelId || !testUrl.trim()"
      class="w-[min(560px,calc(100%-2rem))]"
      @confirm="submitTest"
      @cancel="closeTest"
      @close="closeTest"
    >
      <div class="grid grid-cols-1 gap-4">
        <div class="space-y-2">
          <label class="text-sm font-medium">QQ 连接</label>
          <YdSelect v-model="testConnectionId" class="w-full" placeholder="选择连接" :options="connectionOptions" :disabled="submittingTest" />
        </div>
        <div class="space-y-2">
          <label class="text-sm font-medium">群聊</label>
          <YdSelect v-model="testChannelId" class="w-full" placeholder="选择群聊" :options="groupOptions" :disabled="!testConnectionId || submittingTest" />
          <p class="text-xs text-muted-foreground">官方 QQ 没有历史群列表，选项来自本进程收到过的群消息。群名缺失时可先到策略页发识别消息并写备注。</p>
        </div>
        <div class="space-y-2">
          <label class="text-sm font-medium">媒体链接</label>
          <YdInput v-model="testUrl" class="w-full" type="url" placeholder="粘贴抖音或 Bilibili 链接" :disabled="submittingTest" />
        </div>
      </div>
    </YdModal>
</template>

<style scoped>
.media-table-content { display: flex; flex-direction: column; min-height: 0; gap: 12px; }
.media-table-content > :last-child { flex: 1; min-height: 0; overflow: auto; }
</style>
