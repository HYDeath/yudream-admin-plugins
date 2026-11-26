<script setup lang="ts">
import type { ActionMenuItem, TableColumn, YdListToolbarStatusItem } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Feedback } from '../types'
import { YdLoadingOverlay, YdButton, YdIcon, YdInput, YdListToolbar, YdTablePageLayout, YdPagination, YdFilterSelect, YdResponsiveEnhancedTable, YdTooltip, useYdModal, useYdToast } from '@yudream/components'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { createFeedbackUserApi } from '../api/feedback-api'
import FeedbackSeverityTag from '../components/FeedbackSeverityTag.vue'
import FeedbackStatusTag from '../components/FeedbackStatusTag.vue'
import FeedbackTypeTag from '../components/FeedbackTypeTag.vue'
import { STATUS_OPTIONS, TYPE_OPTIONS, assigneeNames, errorMessage } from '../composables/utils'

/** 我的反馈：只服务当前登录者，服务端已把数据范围收敛到本人，前端不做任何越界筛选。 */
const props = defineProps<{ sdk: YuDreamPluginSdk }>()

const api = createFeedbackUserApi(props.sdk)
const router = useRouter()
const toast = useYdToast()
const confirm = useYdModal()

const loading = ref(false)
const rows = ref<Feedback[]>([])
const pager = reactive({ page: 1, size: 10, total: 0 })
// 「未完结」不是后端的 status 枚举，而是「只看未完结」的独立开关，与状态选择框互斥。
const filters = reactive({ keyword: '', status: '', type: '', openOnly: false })
const stats = reactive({ total: 0, pending: 0, processing: 0, open: 0, resolved: 0, archived: 0 })

const columns: TableColumn<Feedback>[] = [
  { fixed: 'left', id: 'title', header: '反馈内容', minWidth: 260 },
  { id: 'type', header: '类型', width: 110 },
  { id: 'severity', header: '严重程度', width: 100 },
  { id: 'status', header: '处理状态', width: 110 },
  { id: 'assignee', header: '处理人', width: 140 },
  { accessorKey: 'commentCount', header: '往来', width: 90 },
  { accessorKey: 'updatedAtLabel', header: '最近更新', width: 150 },
]

/** 状态筛选定义：键与服务端查询范围一一对应。 */
type QuickRange = 'all' | 'open' | 'pending' | 'processing' | 'resolved' | 'archived'

const statCards: Array<{ key: QuickRange, label: string }> = [
  { key: 'all', label: '全部反馈' },
  { key: 'open', label: '处理中合计' },
  { key: 'pending', label: '待处理' },
  { key: 'processing', label: '跟进中' },
  { key: 'resolved', label: '已解决' },
  { key: 'archived', label: '已归档' },
]

/** 统计卡当前激活范围：与状态选择框、未完结开关共用同一套筛选语义。 */
const quickRange = computed<QuickRange>(() => {
  if (filters.openOnly) {
    return 'open'
  }
  return (filters.status || 'all') as QuickRange
})

function quickCount(range: QuickRange): number {
  if (range === 'open') {
    return stats.open
  }
  if (range === 'all') {
    return stats.total
  }
  return stats[range]
}

/** 关键词随输入自动搜索（400ms 防抖），回车立即执行。 */
let keywordTimer: ReturnType<typeof setTimeout> | null = null

watch(() => filters.keyword, () => {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
  }
  keywordTimer = setTimeout(() => {
    keywordTimer = null
    applyFilters()
  }, 400)
})

onMounted(() => {
  void Promise.all([load(), loadStats()])
})

async function loadStats() {
  try {
    const data = await api.stats()
    stats.total = data.total
    stats.pending = data.pending
    stats.processing = data.processing
    stats.open = data.open
    stats.resolved = data.resolved
    stats.archived = data.archived
  }
  catch {
    // 统计为辅助信息，失败时保留上一次数值，不阻断列表
  }
}

async function load() {
  loading.value = true
  try {
    const data = await api.list({
      keyword: filters.keyword,
      status: filters.status,
      type: filters.type,
      open: filters.openOnly ? 'true' : '',
      page: pager.page,
      size: pager.size,
    })
    rows.value = data.records ?? []
    pager.total = data.total ?? 0
    // 删除/撤回后可能落在空页，回退到最后一个有效页，避免用户看到空表却还有数据。
    if (rows.value.length === 0 && pager.page > 1) {
      pager.page = Math.max(1, Math.ceil(pager.total / pager.size))
      await load()
    }
  }
  catch (cause: unknown) {
    rows.value = []
    pager.total = 0
    toast.error(errorMessage(cause, '反馈列表加载失败'))
  }
  finally {
    loading.value = false
  }
}

function applyFilters() {
  pager.page = 1
  void load()
}

/** 回车立即搜索：清掉尚未触发的防抖定时器，避免同值重复请求。 */
function searchNow() {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
    keywordTimer = null
  }
  applyFilters()
}

function applyQuickFilter(range: QuickRange) {
  const target = quickRange.value === range ? 'all' : range
  filters.openOnly = target === 'open'
  filters.status = target === 'open' || target === 'all' ? '' : target
  applyFilters()
}

function resetFilters() {
  filters.keyword = ''
  filters.status = ''
  filters.type = ''
  filters.openOnly = false
  applyFilters()
}

function onPageChange() {
  void load()
}

function onSizeChange() {
  pager.page = 1
  void load()
}

function openDetail(row: Feedback) {
  void router.push(`/platform/plugins/feedback/me/feedbacks/${row.id}`)
}

function createFeedback() {
  void router.push('/platform/plugins/feedback/me/feedbacks/new')
}
/** 列表里的快捷归档：管理员给出结论后才出现，归档是终态，先二次确认。 */
function confirmArchive(row: Feedback) {
  confirm.confirm({
    title: '归档反馈',
    content: `确认归档「${row.title}」吗？归档后不能再修改内容，但仍可追加说明。`,
    onConfirm: async () => {
      try {
        await api.archive(row.id)
        toast.success('反馈已归档')
        await Promise.all([load(), loadStats()])
      }
      catch (cause: unknown) {
        toast.error(errorMessage(cause, '归档失败'))
      }
    },
  })
}
const statusItems = computed<YdListToolbarStatusItem[]>(() => statCards.map(card => ({
  value: card.key,
  label: card.label,
  count: quickCount(card.key),
  tone: card.key === 'resolved' ? 'ok' : card.key === 'pending' ? 'bad' : 'neutral',
})))
const statusFilter = computed({
  get: () => quickRange.value,
  set: (value: string) => applyQuickFilter(value as QuickRange),
})
const rowActions: ActionMenuItem<Feedback>[] = [
  { label: '查看', icon: 'morph:eye', onClick: openDetail },
  { label: '归档', icon: 'morph:archive', visible: row => row.canArchive, onClick: confirmArchive },
]
</script>

<template>
  <YdTablePageLayout title="我的反馈">
    <template #actions>
      <YdButton @click="createFeedback"><YdIcon name="i-ri:add-line" />提交反馈</YdButton>
    </template>
    <template #search>
      <YdListToolbar v-model:status="statusFilter" :status-items="statusItems" :status-ratio="false">
        <template #search>
          <YdInput v-model="filters.keyword" placeholder="搜索标题或描述，输入后自动搜索" clearable @keydown.enter="searchNow" />
        </template>
        <template #filters>
          <YdFilterSelect v-model="filters.status" width="100%" :min-width="0" :options="STATUS_OPTIONS" :disabled="filters.openOnly" aria-label="处理状态" @change="applyFilters" />
          <YdFilterSelect v-model="filters.type" width="100%" :min-width="0" :options="TYPE_OPTIONS" aria-label="反馈类型" @change="applyFilters" />
        </template>
        <template #actions>
          <YdButton variant="outline" @click="resetFilters">重置</YdButton>
          <YdButton @click="applyFilters">筛选</YdButton>
        </template>
      </YdListToolbar>
      <p class="mt-2 text-xs text-muted-foreground">全部反馈不含已归档记录，可选择「已归档」查看。</p>
    </template>
    <template #table>
      <YdLoadingOverlay :loading="loading">
        <YdResponsiveEnhancedTable :columns="columns" :data="rows" :actions="rowActions" row-key="id" table-root-class="rounded-lg overflow-hidden" table-class="min-w-[1040px]" column-visibility border stripe empty-text="暂无反馈，可提交反馈或调整筛选条件">
          <template #cell-title="{ row }">
            <div class="fb-title-cell">
              <span class="fb-title-cell__title" :title="row.original.title">{{ row.original.title }}</span>
              <span class="fb-title-cell__desc" :title="row.original.description">{{ row.original.description }}</span>
            </div>
          </template>

          <template #cell-type="{ row }">
            <FeedbackTypeTag :type="row.original.type" :label="row.original.typeLabel" />
          </template>

          <template #cell-severity="{ row }">
            <FeedbackSeverityTag :severity="row.original.severity" :label="row.original.severityLabel" />
          </template>

          <template #cell-status="{ row }">
            <FeedbackStatusTag :status="row.original.status" :label="row.original.statusLabel" />
          </template>

          <template #cell-assignee="{ row }">
            <span v-if="row.original.assignees.length" class="fb-person" :title="assigneeNames(row.original.assignees)">
              {{ assigneeNames(row.original.assignees) }}
            </span>
            <span v-else class="fb-person is-empty">待指派</span>
          </template>

          <template #cell-commentCount="{ row }">
            <YdTooltip :text="row.original.commentCount > 0 ? '含官方回复与你的补充说明' : '暂无往来记录'">
              <span class="fb-count">{{ row.original.commentCount }} 条</span>
            </YdTooltip>
          </template>

        </YdResponsiveEnhancedTable>
      </YdLoadingOverlay>
    </template>
    <template #footer>
      <YdPagination v-model:page="pager.page" v-model:size="pager.size" :total="pager.total" @page-change="onPageChange" @size-change="onSizeChange" />
    </template>
  </YdTablePageLayout>
</template>

<style scoped>
.fb-title-cell {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.fb-title-cell__title {
  overflow: hidden;
  color: var(--fb-text-1);
  font-size: 13px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fb-title-cell__desc {
  overflow: hidden;
  color: var(--fb-text-3);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fb-person {
  overflow: hidden;
  display: block;
  color: var(--fb-text-2);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fb-person.is-empty {
  color: var(--fb-text-4);
}

.fb-count {
  color: var(--fb-text-2);
  font-size: 12px;
}

</style>
