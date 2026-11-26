<script setup lang="ts">
import { YdListToolbar } from '@yudream/components'
import {
  YdAlert, YdButton, YdFilterSelect, YdLoadingOverlay, YdPagination, YdResponsiveEnhancedTable,
  YdTablePageLayout, useYdModal, useYdToast, type StatusColumn, type TableColumn,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { activityPermission } from '../api/activity-api'
import { activityError, activityTime, type ActivityRun } from '../activity-types'
import { useActivityScope } from '../composables/useActivityScope'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const { api, connectionId, channelId, selection, officialNotice, connectionOptions, groupOptions, ready, loadingScope, scopeError, initialize } = useActivityScope(props.sdk)
const modal = useYdModal()
const toast = useYdToast()
const records = ref<ActivityRun[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const loading = ref(false)
const resetting = ref(false)
const error = ref('')
let generation = 0
let disposed = false
let pollTimer: ReturnType<typeof setTimeout> | undefined
const canSend = computed(() => activityPermission(props.sdk, 'send'))
const columns: TableColumn<ActivityRun>[] = [
  { accessorKey: 'scheduledDate', header: '执行日期', width: 140, fixed: 'left' },
  { id: 'schedule', header: '计划时间', minWidth: 200 },
  { id: 'trigger', header: '触发方式', width: 120 },
  { accessorKey: 'attempts', header: '尝试次数', width: 100 },
  { accessorKey: 'inactiveCount', header: '潜水人数', width: 100 },
  { id: 'detail', header: '结果详情', minWidth: 260 },
  { id: 'updatedAt', header: '更新时间', minWidth: 180 },
]
const statusColumn: StatusColumn<ActivityRun> = {
  statusKey: 'status', header: '状态', width: 120,
  statusMap: {
    QUEUED: { label: '等待检测', variant: 'secondary', tone: 'info' },
    CHECKING: { label: '检测中', variant: 'default', tone: 'info' },
    SENDING: { label: '发送中', variant: 'default', tone: 'info' },
    SENT: { label: '已发送', variant: 'default', tone: 'success' },
    EMPTY: { label: '无需播报', variant: 'secondary', tone: 'neutral' },
    FAILED: { label: '失败', variant: 'destructive', tone: 'danger' },
    UNKNOWN: { label: '待确认', variant: 'default', tone: 'warning' },
  },
}

async function load() {
  if (pollTimer) { clearTimeout(pollTimer); pollTimer = undefined }
  const current = ++generation
  if (!ready.value) { records.value = []; total.value = 0; loading.value = false; return }
  loading.value = true
  error.value = ''
  try {
    const result = await api.runs(connectionId.value, channelId.value, page.value, size.value)
    if (disposed || current !== generation) return
    records.value = result.records; total.value = result.total
    if (result.records.some(run => ['QUEUED', 'CHECKING', 'SENDING'].includes(run.status))) pollTimer = setTimeout(() => void load(), 5000)
  }
  catch (cause) { if (!disposed && current === generation) { records.value = []; total.value = 0; error.value = activityError(cause, '加载播报记录失败') } }
  finally { if (!disposed && current === generation) loading.value = false }
}

function confirmReset() {
  const connection = connectionId.value
  const group = channelId.value
  modal.confirm({
    title: '重置今日播报', content: '请先确认群内是否已收到消息。重置后，到达设定时间的任务会再次检查并可能重复发送，原播报记录会保留。',
    onConfirm: async () => {
      resetting.value = true
      try { await api.reset(connection, group); toast.success('已重置该群今日播报状态'); await load() }
      catch (cause) { error.value = activityError(cause); toast.error(error.value) }
      finally { resetting.value = false }
    },
  })
}

watch([connectionId, channelId, ready], () => { page.value = 1; records.value = []; total.value = 0; void load() })
watch([page, size], () => void load())
onBeforeUnmount(() => { disposed = true; generation++; if (pollTimer) clearTimeout(pollTimer) })
</script>

<template>
  <YdTablePageLayout title="活跃度播报" :search-default-folded="false">
    <template #search>
      <YdListToolbar>
        <template #search></template>
        <template #filters>
          <YdFilterSelect v-model="connectionId" :options="connectionOptions" width="100%" :min-width="0" :disabled="resetting || loadingScope" placeholder="选择 QQ 连接" aria-label="QQ 连接" />
          <YdFilterSelect v-model="selection" :options="groupOptions" width="100%" :min-width="0" :disabled="resetting || loadingScope || !connectionId" placeholder="选择群聊" aria-label="群聊" />
        </template>
        <template #actions>
          <YdButton variant="outline" :disabled="!ready || loading" @click="load">筛选</YdButton>
        </template>
      </YdListToolbar>
    </template>
    <template #actions><YdButton v-if="canSend" variant="outline" :disabled="!ready || resetting" @click="confirmReset">重置今日播报</YdButton></template>
    <template #table>
      <div class="flex min-h-0 flex-col gap-3">
        <YdAlert v-if="officialNotice" title="官方 QQ 统计范围" :description="officialNotice" />
        <YdAlert v-if="scopeError" variant="destructive" title="连接加载未完成"><p>{{ scopeError }}</p><YdButton size="sm" variant="outline" :disabled="loadingScope" @click="initialize">重试连接</YdButton></YdAlert>
        <YdAlert v-if="error" variant="destructive" title="操作未完成" :description="error" />
        <YdAlert title="发送状态说明" description="明确失败的定时任务最多尝试 3 次；发送超时或执行中断标为待确认，停止自动重试。重置前请检查群内消息，避免重复发送。" />
        <YdLoadingOverlay :loading="loading || resetting">
          <YdResponsiveEnhancedTable row-key="id" :columns="columns" :data="records" :status-column="statusColumn" column-visibility border stripe empty-text="暂无播报记录" table-root-class="overflow-hidden rounded-lg">
            <template #cell-schedule="{ row }">{{ row.original.pushTime }} · {{ row.original.timeZone }}</template>
            <template #cell-trigger="{ row }">{{ row.original.trigger === 'MANUAL' ? '手动播报' : '每日定时' }}</template>
            <template #cell-detail="{ row }">
              <p class="break-words">{{ row.original.error || (row.original.status === 'SENT' ? `已确认交付 ${row.original.messageIds.length} 条消息` : '等待执行结果') }}</p>
              <p v-if="row.original.status === 'FAILED' && row.original.attempts < 3 && row.original.trigger === 'SCHEDULED'" class="text-xs text-muted-foreground">下次尝试：{{ activityTime(row.original.nextRetryAt) }}</p>
            </template>
            <template #cell-updatedAt="{ row }">{{ activityTime(row.original.updatedAt) }}</template>
          </YdResponsiveEnhancedTable>
        </YdLoadingOverlay>
      </div>
    </template>
    <template #footer><YdPagination v-model:page="page" v-model:size="size" :total="total" /></template>
  </YdTablePageLayout>
</template>
