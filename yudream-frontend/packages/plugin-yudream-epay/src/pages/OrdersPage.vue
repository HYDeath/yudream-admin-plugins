<script setup lang="ts">
import type { ActionMenuItem, StatusColumn, TableColumn, YdTablePickerQuery, YdTablePickerResult } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { EpayOrder, Merchant } from '../types'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { YdAlert, YdButton, YdEmpty, YdListToolbar, YdLoadingOverlay, YdTablePageLayout, YdPagination, YdResponsiveEnhancedTable, YdResult, YdTablePicker, useYdModal, useYdToast } from '@yudream/components'
import { can, createEpayApi, errorMessage } from '../api/epay-api'
import { notificationSummary } from '../utils/notification'
import { time, timeZone } from '../utils/time'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createEpayApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const rows = ref<EpayOrder[]>([])
const loading = ref(true)
const error = ref('')
const retrying = ref<string | null>(null)
const merchantSelection = ref<string[]>([])
const appliedPid = ref('')
const pager = reactive({ page: 1, size: 10, total: 0 })
let loadId = 0
const merchantColumns: TableColumn<Merchant>[] = [{ accessorKey: 'name', header: '商户名称' }, { accessorKey: 'pid', header: 'PID' }]
const columns: TableColumn<EpayOrder>[] = [
  { accessorKey: 'outTradeNo', header: '商户订单号', width: 180, fixed: 'left' },
  { accessorKey: 'pid', header: '商户 PID', width: 150 },
  { accessorKey: 'name', header: '商品名称', width: 150 },
  { accessorKey: 'money', header: '金额（元）', width: 120 },
  { id: 'notification', header: '商户通知', width: 300 },
  { accessorKey: 'createdAt', header: '创建时间', width: 180 },
  { accessorKey: 'paidAt', header: '支付时间', width: 180 },
  { accessorKey: 'tradeNo', header: '平台订单号', width: 250 },
]
const statusColumn: StatusColumn<EpayOrder> = {
  statusKey: 'status', header: '支付状态', width: 100,
  statusMap: { CREATED: { label: '下单中', variant: 'secondary', tone: 'neutral' }, PAYING: { label: '待支付', variant: 'default', tone: 'warning' }, PAID: { label: '已支付', variant: 'default', tone: 'success' } },
}
const rowActions = computed<ActionMenuItem<EpayOrder>[]>(() => can(props.sdk, 'send') ? [
  { label: '重试通知', icon: 'morph:send', visible: row => row.status === 'PAID', disabled: Boolean(retrying.value), onClick: row => confirmRetry(row) },
] : [])
async function fetchMerchants(query: YdTablePickerQuery): Promise<YdTablePickerResult<Merchant>> {
  const result = await api.merchants(query.page, query.size, query.keyword)
  return { list: result.records, total: Number(result.total) }
}
async function load() {
  const id = ++loadId
  loading.value = true
  error.value = ''
  try {
    const result = await api.orders(pager.page, pager.size, appliedPid.value)
    if (id !== loadId) return
    pager.total = Number(result.total)
    const lastPage = Math.max(1, Math.ceil(pager.total / pager.size))
    if (pager.page > lastPage) { pager.page = lastPage; await load(); return }
    rows.value = result.records
  }
  catch (e) { if (id === loadId) error.value = errorMessage(e) }
  finally { if (id === loadId) loading.value = false }
}
function filter() { appliedPid.value = merchantSelection.value[0] ?? ''; pager.page = 1; void load() }
function reset() { merchantSelection.value = []; appliedPid.value = ''; pager.page = 1; void load() }
function confirmRetry(order: EpayOrder) {
  const dialog = modal.confirm({ title: '重试商户通知', content: `将为订单“${order.outTradeNo}”重新发送支付通知。商户平台应按订单号幂等处理。`, beforeClose: async (action, done) => {
    if (retrying.value) return
    if (action !== 'confirm') { done(); return }
    retrying.value = order.tradeNo
    dialog.update({ confirmButtonLoading: true })
    try { await api.retry(order.tradeNo); toast.success('已加入通知重试队列'); await load(); done() }
    catch (e) { toast.error(errorMessage(e)) }
    finally { retrying.value = null; dialog.update({ confirmButtonLoading: false }) }
  } })
}
onMounted(load)
onBeforeUnmount(() => { loadId++ })
</script>

<template>
  <YdTablePageLayout title="外部收款订单">
    <template #search>
      <YdListToolbar>
        <template #search><YdTablePicker v-model="merchantSelection" :columns="merchantColumns" :fetcher="fetchMerchants" row-key="pid" label-key="name" :multiple="false" title="筛选商户" placeholder="全部商户" /></template>
        <template #actions><YdButton variant="outline" :disabled="loading" @click="reset">重置</YdButton><YdButton :disabled="loading" @click="filter">筛选</YdButton></template>
      </YdListToolbar>
    </template>
    <template #table>
      <p class="mb-3 text-sm text-muted-foreground">已支付与商户通知分别记录；时间按浏览器本地时区 {{ timeZone }} 显示。</p>
      <YdAlert v-if="error && rows.length" variant="destructive" :description="error" />
      <YdLoadingOverlay :loading="loading || Boolean(retrying)" class="min-h-48">
        <YdResult v-if="error && !rows.length" status="error" title="订单加载失败" :description="error"><template #action><YdButton variant="outline" @click="load">重新加载</YdButton></template></YdResult>
        <YdResponsiveEnhancedTable v-else row-key="tradeNo" :empty-text="appliedPid ? '该商户暂无收款订单，可重置筛选查看全部商户' : '暂无外部收款订单，外部平台发起支付后将在此显示'" table-class="min-w-[1690px]" :columns="columns" :data="rows" :actions="rowActions" :show-actions="rowActions.length > 0" :status-column="statusColumn" :column-visibility="false" :sortable="false" border stripe>
          <template #empty><YdEmpty v-if="!loading" :title="appliedPid ? '该商户暂无收款订单' : '暂无外部收款订单'" :description="appliedPid ? '可重置筛选查看全部商户' : '外部平台发起支付后将在此显示'" /></template>
          <template #cell-notification="{ row }">{{ notificationSummary(row.original) }}</template>
          <template #cell-createdAt="{ row }">{{ time(row.original.createdAt) }}</template>
          <template #cell-paidAt="{ row }">{{ time(row.original.paidAt) }}</template>
        </YdResponsiveEnhancedTable>
      </YdLoadingOverlay>
    </template>
    <template #footer><YdPagination v-model:page="pager.page" v-model:size="pager.size" :total="pager.total" @page-change="load" @size-change="pager.page = 1; load()" /></template>
  </YdTablePageLayout>
</template>
