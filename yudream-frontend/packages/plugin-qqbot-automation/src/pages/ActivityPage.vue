<script setup lang="ts">
import { YdListToolbar } from '@yudream/components'
import {
  YdAlert, YdButton, YdFilterSelect, YdForm, YdFormItem, YdInput, YdLoadingOverlay,
  YdModal, YdPagination, YdResponsiveEnhancedTable, YdTablePageLayout, useYdModal, useYdToast,
  type ActionMenuItem, type StatusColumn, type TableColumn,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { activityPermission } from '../api/activity-api'
import { activityError, activityTime, type ActivityMember, type ActivityMembersPage } from '../activity-types'
import { useActivityScope } from '../composables/useActivityScope'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const { api, connectionId, channelId, selection, isOfficial, officialNotice, connectionOptions, groupOptions, ready, loadingScope, scopeError, initialize } = useActivityScope(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const records = ref<ActivityMember[]>([])
const summary = ref<ActivityMembersPage['summary']>({ total: 0, active: 0, inactive: 0, unobserved: 0 })
const total = ref(0)
const page = ref(1)
const size = ref(10)
const keyword = ref('')
const status = ref('ALL')
const appliedKeyword = ref('')
const appliedStatus = ref('')
const error = ref('')
const loading = ref(false)
const working = ref(false)
const enabled = ref(false)
const syncedAt = ref('')
const syncError = ref('')
const rosterWarning = ref('')
const aliasMember = ref<ActivityMember | null>(null)
const aliasDraft = ref('')
const aliasOpen = ref(false)
let generation = 0
let disposed = false
const canEdit = computed(() => activityPermission(props.sdk, 'edit'))
const canSend = computed(() => activityPermission(props.sdk, 'send'))
const canPurge = computed(() => activityPermission(props.sdk, 'purge'))
const statusOptions = computed(() => [{ label: '全部状态', value: 'ALL' }, { label: '活跃', value: 'ACTIVE' }, { label: isOfficial.value ? '未观察到发言' : '潜水', value: 'INACTIVE' }, { label: '观察中', value: 'UNOBSERVED' }])
const columns = computed<TableColumn<ActivityMember>[]>(() => [
  { accessorKey: 'nickname', header: '成员', minWidth: 160, fixed: 'left' },
  { accessorKey: 'id', header: isOfficial.value ? '成员 OpenID' : 'QQ 号', minWidth: 140 },
  { id: 'lastSeenAt', header: '最后发言', minWidth: 200 },
  { accessorKey: 'silentDays', header: isOfficial.value ? '未观察到发言天数' : '未发言天数', width: 130 },
  { id: 'firstObservedAt', header: '首次观察', minWidth: 180 },
])
const statusColumn = computed<StatusColumn<ActivityMember>>(() => ({
  statusKey: 'status', header: '状态', width: 110,
  statusMap: {
    ACTIVE: { label: '活跃', variant: 'default', tone: 'success' },
    INACTIVE: { label: isOfficial.value ? '未观察到发言' : '潜水', variant: 'default', tone: 'warning' },
    UNOBSERVED: { label: '观察中', variant: 'secondary', tone: 'neutral' },
  },
}))
const rowActions = computed<ActionMenuItem<ActivityMember>[]>(() => canEdit.value ? [{
  label: '设置成员备注', onClick: row => { aliasMember.value = row; aliasDraft.value = row.alias; aliasOpen.value = true },
}] : [])

function fail(cause: unknown) { error.value = activityError(cause); toast.error(error.value) }

async function load() {
  const current = ++generation
  if (!ready.value) { records.value = []; total.value = 0; loading.value = false; return }
  loading.value = true
  error.value = ''
  try {
    const result = await api.members(connectionId.value, channelId.value, page.value, size.value, appliedKeyword.value, appliedStatus.value)
    if (disposed || current !== generation) return
    records.value = result.records; total.value = result.total; summary.value = result.summary
    syncedAt.value = result.syncedAt; syncError.value = result.syncError; rosterWarning.value = result.rosterWarning || ''; enabled.value = result.enabled
    if (page.value > 1 && !result.records.length && result.total) page.value = Math.max(1, Math.ceil(result.total / size.value))
  }
  catch (cause) { if (!disposed && current === generation) { records.value = []; total.value = 0; error.value = activityError(cause, '加载活跃度失败') } }
  finally { if (!disposed && current === generation) loading.value = false }
}

function applyFilters() {
  appliedKeyword.value = keyword.value.trim(); appliedStatus.value = status.value === 'ALL' ? '' : status.value
  if (page.value !== 1) page.value = 1
  else void load()
}

async function synchronize() {
  working.value = true
  try { await api.sync(connectionId.value, channelId.value); toast.success(isOfficial.value ? '已更新可获取的成员，请查看统计范围提示' : '群成员已同步'); await load() }
  catch (cause) { fail(cause) }
  finally { working.value = false }
}

function confirmBroadcast() {
  const connection = connectionId.value
  const group = channelId.value
  modal.confirm({
    title: '发送活跃度播报', content: '将立即检查并向当前所选 QQ 群发送潜水提醒；无潜水成员时不发送。手动播报独立于每日定时任务。',
    onConfirm: async () => {
      working.value = true
      try {
        const result = await api.broadcast(connection, group)
        if (result.status === 'SENT') toast.success('活跃度播报已发送')
        else if (result.status === 'EMPTY') toast.success('没有达到阈值的成员，无需发送')
        else if (result.status === 'QUEUED') toast.success('播报任务已创建，请在「活跃度播报」查看结果')
        else toast.error(result.error || '播报未确认成功，请查看活跃度播报记录')
        await load()
      }
      catch (cause) { fail(cause) }
      finally { working.value = false }
    },
  })
}

function confirmClear() {
  const connection = connectionId.value
  const group = channelId.value
  modal.confirm({
    title: '清除成员观察记录', content: '将永久删除所选群的全部成员观察记录和自定义备注，播报审计会保留。监测开启时将重新同步和采集。',
    onConfirm: async () => {
      working.value = true
      try { await api.clear(connection, group); page.value = 1; toast.success('该群成员记录已清除'); await load() }
      catch (cause) { fail(cause) }
      finally { working.value = false }
    },
  })
}

async function saveAlias() {
  if (!aliasMember.value || working.value) return
  working.value = true
  try {
    await api.alias(connectionId.value, channelId.value, aliasMember.value.id, aliasDraft.value)
    aliasOpen.value = false; aliasMember.value = null; aliasDraft.value = ''; toast.success('成员备注已保存'); await load()
  }
  catch (cause) { fail(cause) }
  finally { working.value = false }
}

watch([connectionId, channelId, ready], () => {
  aliasOpen.value = false; aliasMember.value = null; aliasDraft.value = ''
  records.value = []; summary.value = { total: 0, active: 0, inactive: 0, unobserved: 0 }; syncedAt.value = ''; syncError.value = ''; rosterWarning.value = ''; enabled.value = false
  page.value = 1; void load()
})
watch([page, size], () => void load())
onBeforeUnmount(() => { disposed = true; generation++ })
</script>

<template>
  <YdTablePageLayout title="群活跃度" :search-default-folded="false">
    <template #search>
      <YdListToolbar>
        <template #search></template>
        <template #filters>
          <YdFilterSelect v-model="connectionId" :options="connectionOptions" width="100%" :min-width="0" placeholder="选择 QQ 连接" :disabled="working || loadingScope" aria-label="QQ 连接" />
          <YdFilterSelect v-model="selection" :options="groupOptions" width="100%" :min-width="0" placeholder="选择群聊" :disabled="working || loadingScope || !connectionId" aria-label="群聊" />
          <YdInput v-model="keyword" placeholder="搜索成员或标识" aria-label="搜索成员" @keydown.enter="applyFilters" />
          <YdFilterSelect v-model="status" :options="statusOptions" width="100%" :min-width="0" aria-label="成员状态" />
        </template>
        <template #actions>
          <YdButton variant="outline" :disabled="!ready || loading" @click="applyFilters">筛选</YdButton>
        </template>
      </YdListToolbar>
    </template>
    <template #actions>
      <YdButton v-if="canEdit" variant="outline" :disabled="!ready || working" @click="synchronize">同步成员</YdButton>
      <YdButton v-if="canSend" :disabled="!ready || working || !enabled" @click="confirmBroadcast">立即播报</YdButton>
      <YdButton v-if="canPurge" variant="destructive" :disabled="!ready || working || !summary.total" @click="confirmClear">清除记录</YdButton>
    </template>
    <template #table>
      <div class="flex min-h-0 flex-col gap-3">
        <YdAlert v-if="officialNotice" title="官方 QQ 统计范围" :description="officialNotice" />
        <YdAlert v-if="scopeError" variant="destructive" title="连接加载未完成"><p>{{ scopeError }}</p><YdButton size="sm" variant="outline" :disabled="loadingScope" @click="initialize">重试连接</YdButton></YdAlert>
        <YdAlert v-if="error" variant="destructive" title="加载或操作失败" :description="error" />
        <YdAlert v-if="rosterWarning" title="成员列表不完整" :description="rosterWarning" />
        <YdAlert v-if="syncError" variant="destructive" title="成员同步未完成" :description="syncError" />
        <YdAlert v-if="ready && !enabled" title="本群尚未启用监测" description="可手动同步成员预览；请在「活跃度设置」中为该群启用监测，或启用连接默认规则。" />
        <p v-if="ready" class="text-sm text-muted-foreground">监测 {{ summary.total }} 人 · 活跃 {{ summary.active }} · {{ isOfficial ? '未观察到发言' : '潜水' }} {{ summary.inactive }} · 观察中 {{ summary.unobserved }} · 成员同步：{{ activityTime(syncedAt) }}</p>
        <YdLoadingOverlay :loading="loading || working">
          <YdResponsiveEnhancedTable row-key="id" :columns="columns" :data="records" :actions="rowActions" :status-column="statusColumn" column-visibility border stripe empty-text="暂无成员记录，请选择群聊并同步成员" table-root-class="overflow-hidden rounded-lg">
            <template #cell-lastSeenAt="{ row }">
              <div>{{ row.original.lastSeenAt ? activityTime(row.original.lastSeenAt) : '尚未观察到发言' }}</div>
              <p class="text-xs text-muted-foreground">{{ row.original.lastSeenSource === 'PLATFORM' ? '来源：群成员接口' : row.original.lastSeenSource === 'MESSAGE' ? '来源：已收到的群消息' : '从首次观察开始计时' }}</p>
            </template>
            <template #cell-firstObservedAt="{ row }">{{ activityTime(row.original.firstObservedAt) }}</template>
          </YdResponsiveEnhancedTable>
        </YdLoadingOverlay>
      </div>
    </template>
    <template #footer><YdPagination v-model:page="page" v-model:size="size" :total="total" /></template>
  </YdTablePageLayout>
  <YdModal v-model="aliasOpen" title="设置成员备注" description="备注用于后台列表和潜水提醒；留空恢复群名片或昵称。" :show-cancel-button="true" :confirm-button-loading="working" :confirm-button-disabled="working" @confirm="saveAlias" @close="aliasMember = null; aliasDraft = ''" @cancel="aliasOpen = false">
    <YdForm :model="{ alias: aliasDraft }"><YdFormItem :label="aliasMember?.nickname || '成员备注'"><YdInput v-model="aliasDraft" :maxlength="80" :disabled="working" /></YdFormItem></YdForm>
  </YdModal>
</template>
