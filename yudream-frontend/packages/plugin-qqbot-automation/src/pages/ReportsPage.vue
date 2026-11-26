<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdDrawer, YdFilterSelect, YdListToolbar, YdLoadingOverlay, YdPagination, YdResponsiveEnhancedTable, YdSelect, YdTablePageLayout, YdTextarea, useYdToast, type ActionMenuItem, type StatusColumn, type TableColumn } from '@yudream/components'
import { useCommunityScope } from '../composables/useCommunityScope'
import type { CommunityReport, CommunityReview } from '../types'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const { api, connectionId, channelId, connectionOptions, groupOptions, scopeError, retryScope } = useCommunityScope(props.sdk)
const toast = useYdToast()
const status = ref(''), page = ref(1), size = ref(10), total = ref(0)
const rows = ref<CommunityReport[]>([]), selected = ref<CommunityReport | null>(null)
const loading = ref(false), saving = ref(false), editorOpen = ref(false), error = ref(''), reviewError = ref('')
const note = ref(''), action = ref<CommunityReview['action']>('CONFIRM')
let generation = 0
let disposed = false
onScopeDispose(() => { generation++; disposed = true })
const labels: Record<string, string> = { PENDING: '待处理', CONFIRMED: '已确认', DISMISSED: '已驳回', REVOKED: '已撤销' }
const notifyLabels: Record<string, string> = { PENDING: '等待发送', SENT: '已交付', PARTIAL: '部分交付', FAILED: '未交付', NO_TARGET: '未配置通知对象', UNKNOWN: '交付结果待核实' }
const statuses = [{ label: '全部状态', value: '' }, ...Object.entries(labels).map(([value, label]) => ({ label, value }))]
const reviewOptions = computed(() => selected.value?.status === 'PENDING' ? [{ label: '确认并累计警告', value: 'CONFIRM' }, { label: '驳回举报', value: 'DISMISS' }] : [{ label: '撤销警告', value: 'REVOKE' }])
const canReview = computed(() => selected.value && ['PENDING', 'CONFIRMED'].includes(selected.value.status))
const columns: TableColumn<CommunityReport>[] = [
  { id: 'targetName', accessorKey: 'targetName', header: '被举报成员', width: 160, fixed: 'left' },
  { id: 'sourceContent', header: '原消息' },
  { id: 'reporterCount', accessorKey: 'reporterCount', header: '独立举报人数', width: 120 },
  { id: 'notification', header: '通知', width: 140 },
  { id: 'createdAt', header: '提交时间', width: 180 },
]
const statusColumn: StatusColumn<CommunityReport> = { statusKey: 'status', header: '处理状态', width: 110, statusMap: {
  PENDING: { label: '待处理', variant: 'secondary', tone: 'warning' }, CONFIRMED: { label: '已确认', variant: 'default', tone: 'success' },
  DISMISSED: { label: '已驳回', variant: 'secondary', tone: 'neutral' }, REVOKED: { label: '已撤销', variant: 'secondary', tone: 'neutral' },
} }
const actions: ActionMenuItem<CommunityReport>[] = [{ label: '查看与处理', icon: 'morph:eye', onClick: row => {
  selected.value = row; action.value = row.status === 'PENDING' ? 'CONFIRM' : 'REVOKE'; note.value = ''; reviewError.value = ''; editorOpen.value = true
} }]
function time(value: string | number) { return new Date(Number(value)).toLocaleString() }
async function load() {
  const request = ++generation
  if (!connectionId.value || !channelId.value) { rows.value = []; total.value = 0; loading.value = false; return }
  loading.value = true; error.value = ''
  try {
    const result = await api.communityReports({ connectionId: connectionId.value, channelId: channelId.value, status: status.value, page: page.value, size: size.value })
    if (request !== generation) return
    rows.value = result.records; total.value = Number(result.total)
    if (page.value > 1 && (page.value - 1) * size.value >= total.value) page.value = Math.max(1, Math.ceil(total.value / size.value))
  } catch (e) { if (request === generation) error.value = e instanceof Error ? e.message : '举报记录加载失败' }
  finally { if (request === generation) loading.value = false }
}
function filter() { if (page.value === 1) void load(); else page.value = 1 }
function beforeDrawerClose(reason: 'confirm' | 'cancel' | 'close', done: () => void) {
  if (saving.value) return
  if (reason === 'confirm') void review()
  else done()
}
async function review() {
  if (!selected.value || saving.value || !canReview.value) return
  if (!note.value.trim()) { reviewError.value = '请填写处理原因'; return }
  saving.value = true; reviewError.value = ''
  const scope = connectionId.value + '/' + channelId.value
  try {
    const result = await api.reviewReport({ connectionId: connectionId.value, channelId: channelId.value, id: selected.value.id, action: action.value, note: note.value.trim() })
    if (disposed || scope !== connectionId.value + '/' + channelId.value) return
    selected.value = result; action.value = 'REVOKE'; note.value = ''
    toast.success('举报处理记录已保存'); await load()
  } catch (e) { if (!disposed && scope === connectionId.value + '/' + channelId.value) reviewError.value = e instanceof Error ? e.message : '处理失败' }
  finally { if (!disposed) saving.value = false }
}
watch([page, size], load)
watch([connectionId, channelId], () => { editorOpen.value = false; selected.value = null; rows.value = []; total.value = 0; page.value = 1; void load() })
</script>
<template>
  <div class="h-full min-h-0">
    <YdTablePageLayout title="举报处理" :show-search="false">
      <template #table>
      <div class="flex h-full min-h-0 flex-col gap-4">
        <YdListToolbar title="举报记录">
          <template #search><YdFilterSelect v-model="status" :width="200" :options="statuses" placeholder="处理状态" aria-label="处理状态" /></template>
          <template #filters>
            <YdFilterSelect v-model="connectionId" :width="200" :options="connectionOptions" placeholder="消息连接" aria-label="消息连接" />
            <YdFilterSelect v-model="channelId" :width="200" :options="groupOptions" placeholder="群聊" aria-label="群聊" />
          </template>
          <template #actions><YdButton variant="outline" @click="status = ''; filter()">重置</YdButton><YdButton :disabled="!channelId || loading" @click="filter">筛选</YdButton></template>
        </YdListToolbar>
        <YdAlert v-if="scopeError || error" variant="destructive" title="记录加载未完成">{{ scopeError || error }}</YdAlert>
        <YdButton v-if="scopeError" variant="outline" class="self-start" @click="retryScope">重试群列表</YdButton>
        <YdAlert v-else-if="!channelId" title="请选择群聊">群友举报开启后，可回复原消息发送 /举报 原因。</YdAlert>
        <div class="min-h-0 flex-1 overflow-auto"><YdLoadingOverlay :loading="loading">
          <YdResponsiveEnhancedTable v-if="channelId && !error" row-key="id" :column-visibility="false" :columns="columns" :status-column="statusColumn" :actions="actions" :data="rows" empty-text="本群没有匹配的举报记录">
            <template #cell-sourceContent="{ row }"><p class="min-w-0 max-w-full whitespace-pre-wrap break-words line-clamp-3">{{ row.original.sourceContent }}</p></template>
            <template #cell-notification="{ row }">{{ notifyLabels[row.original.notification.status] ?? row.original.notification.status }}</template>
            <template #cell-createdAt="{ row }">{{ time(row.original.createdAt) }}</template>
          </YdResponsiveEnhancedTable>
        </YdLoadingOverlay></div>
      </div>
      </template>
      <template #footer><YdPagination v-if="channelId" v-model:page="page" v-model:size="size" :total="total" /></template>
    </YdTablePageLayout>
    <YdDrawer v-model="editorOpen" title="举报详情与处理" description="确认后按当前策略累计警告，并可能触发禁言或移出群聊；撤销记录不会自动撤回已执行的处置。" :confirm-button-disabled="!canReview || saving || !note.trim()" :confirm-button-loading="saving" :before-close="beforeDrawerClose" confirm-button-text="提交处理" cancel-button-text="关闭" :show-cancel-button="true">
      <div v-if="selected" class="space-y-5">
        <dl class="grid grid-cols-[auto_1fr] gap-x-4 gap-y-2 text-sm">
          <dt>举报编号</dt><dd class="break-all">{{ selected.id }}</dd>
          <dt>被举报成员</dt><dd>{{ selected.targetName }}</dd>
          <dt>原消息接收时间</dt><dd>{{ time(selected.sourceReceivedAt) }}</dd>
          <dt>处理状态</dt><dd>{{ labels[selected.status] }}</dd>
          <dt>通知结果</dt><dd>{{ notifyLabels[selected.notification.status] ?? selected.notification.status }}</dd>
          <dt>处置结果</dt><dd>{{ selected.action.message }}</dd>
        </dl>
        <section class="space-y-2"><h3 class="font-medium">原消息</h3><p class="whitespace-pre-wrap break-words">{{ selected.sourceContent }}</p></section>
        <section class="space-y-2"><h3 class="font-medium">举报人及理由</h3><ul class="space-y-3"><li v-for="person in selected.reporters" :key="person.userId"><p>{{ person.name }} · {{ time(person.at) }}</p><p class="whitespace-pre-wrap break-words">{{ person.reason }}</p></li></ul></section>
        <section v-if="selected.notification.deliveries.length" class="space-y-2"><h3 class="font-medium">通知交付</h3><ul><li v-for="delivery in selected.notification.deliveries" :key="delivery.recipient">{{ delivery.recipient }}：{{ delivery.message }}</li></ul></section>
        <section v-if="selected.history.length" class="space-y-2"><h3 class="font-medium">处理记录</h3><ol class="space-y-3"><li v-for="(item, index) in selected.history" :key="index"><p>{{ time(item.at) }} · {{ item.operatorId }} · {{ item.action === 'CONFIRM' ? '确认' : item.action === 'DISMISS' ? '驳回' : '撤销' }}</p><p class="whitespace-pre-wrap break-words">{{ item.note }}</p></li></ol></section>
        <div v-if="canReview" class="space-y-3">
          <YdSelect v-model="action" :options="reviewOptions" aria-label="处理动作" />
          <YdTextarea v-model="note" placeholder="填写处理原因" aria-label="处理原因" :maxlength="500" :disabled="saving" />
          <YdAlert v-if="reviewError" variant="destructive" title="处理未完成">{{ reviewError }}</YdAlert>
        </div>
      </div>
    </YdDrawer>
  </div>
</template>
