<script setup lang="ts">
import type { ActionMenuItem, StatusColumn, TableColumn } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Credentials, Merchant } from '../types'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { YdAlert, YdButton, YdCopyButton, YdEmpty, YdForm, YdFormItem, YdInput, YdListToolbar, YdLoadingOverlay, YdModal, YdTablePageLayout, YdPagination, YdResponsiveEnhancedTable, YdResult, YdSwitch, YdTextarea, useYdModal, useYdToast } from '@yudream/components'
import { can, createEpayApi, errorMessage } from '../api/epay-api'
import { time } from '../utils/time'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createEpayApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const rows = ref<Merchant[]>([])
const loading = ref(true)
const saving = ref(false)
const changing = ref(false)
const error = ref('')
const formError = ref('')
const keyword = ref('')
const appliedKeyword = ref('')
const pager = reactive({ page: 1, size: 10, total: 0 })
const editing = ref<Merchant | null>(null)
const editorVisible = ref(false)
const keyVisible = ref(false)
const issued = ref<Credentials | null>(null)
const formRef = ref<InstanceType<typeof YdForm>>()
const form = reactive({ name: '', enabled: true, origins: '', privateAddresses: '' })
let loadId = 0
const columns: TableColumn<Merchant>[] = [
  { accessorKey: 'name', header: '商户名称', width: 150, fixed: 'left' },
  { accessorKey: 'pid', header: '商户 PID', width: 150 },
  { accessorKey: 'callbackOrigins', header: '回调来源', width: 240 },
  { accessorKey: 'privateCallbackAddresses', header: '可信内网 IP', width: 150 },
  { accessorKey: 'createdAt', header: '创建时间', width: 180 },
]
const statusColumn: StatusColumn<Merchant> = {
  statusKey: 'enabled', header: '状态', width: 100,
  statusMap: { true: { label: '已启用', variant: 'default', tone: 'success' }, false: { label: '已停用', variant: 'secondary', tone: 'neutral' } },
}
const rowActions = computed<ActionMenuItem<Merchant>[]>(() => can(props.sdk, 'edit') ? [
  { label: '编辑', icon: 'morph:pencil', disabled: changing.value, onClick: row => openEditor(row) },
  { label: row => row.enabled ? '停用' : '启用', icon: 'morph:power', disabled: changing.value, onClick: row => toggle(row) },
  { label: '重置密钥', icon: 'morph:key', danger: true, disabled: changing.value, onClick: row => rotate(row) },
] : [])

async function load() {
  const id = ++loadId
  loading.value = true
  error.value = ''
  try {
    const result = await api.merchants(pager.page, pager.size, appliedKeyword.value)
    if (id !== loadId) return
    pager.total = Number(result.total)
    const lastPage = Math.max(1, Math.ceil(pager.total / pager.size))
    if (pager.page > lastPage) { pager.page = lastPage; await load(); return }
    rows.value = result.records
  }
  catch (e) { if (id === loadId) error.value = errorMessage(e) }
  finally { if (id === loadId) loading.value = false }
}
function filter() { appliedKeyword.value = keyword.value.trim(); pager.page = 1; void load() }
function reset() { keyword.value = ''; appliedKeyword.value = ''; pager.page = 1; void load() }
function openEditor(merchant: Merchant | null) {
  editing.value = merchant
  formError.value = ''
  Object.assign(form, { name: merchant?.name ?? '', enabled: merchant?.enabled ?? true, origins: merchant?.callbackOrigins.join('\n') ?? '', privateAddresses: merchant?.privateCallbackAddresses?.join('\n') ?? '' })
  editorVisible.value = true
}
function lines(value: string) { return value.split(/\r?\n/).map(s => s.trim()).filter(Boolean) }
async function save(): Promise<boolean> {
  if (saving.value || !formRef.value) return false
  formError.value = ''
  saving.value = true
  try {
    if (await formRef.value.validate()) return false
    const data = { name: form.name.trim(), enabled: form.enabled, callbackOrigins: lines(form.origins), privateCallbackAddresses: lines(form.privateAddresses) }
    if (editing.value) { await api.updateMerchant(editing.value.pid, data); toast.success('商户已保存') }
    else issued.value = await api.createMerchant(data)
    await load()
    return true
  }
  catch (e) { formError.value = errorMessage(e); return false }
  finally { saving.value = false }
}
async function beforeEditorClose(action: 'confirm' | 'cancel' | 'close', done: () => void) {
  if (saving.value) return
  if (action !== 'confirm' || await save()) done()
}
function clearEditor() {
  editing.value = null
  Object.assign(form, { name: '', enabled: true, origins: '', privateAddresses: '' })
  formError.value = ''
  formRef.value?.clearValidate()
  if (issued.value) keyVisible.value = true
}
function confirmChange(title: string, content: string, operation: () => Promise<void>) {
  const dialog = modal.confirm({ title, content, beforeClose: async (action, done) => {
    if (changing.value) return
    if (action !== 'confirm') { done(); return }
    changing.value = true
    dialog.update({ confirmButtonLoading: true })
    try { await operation(); done() }
    catch (e) { toast.error(errorMessage(e)) }
    finally { changing.value = false; dialog.update({ confirmButtonLoading: false }) }
  } })
}
function toggle(merchant: Merchant) {
  confirmChange(merchant.enabled ? '停用商户' : '启用商户', `确认${merchant.enabled ? '停用' : '启用'}“${merchant.name}”？停用将禁止新下单，已支付订单的通知会继续发送。`, async () => {
    await api.updateMerchant(merchant.pid, { name: merchant.name, enabled: !merchant.enabled, callbackOrigins: merchant.callbackOrigins, privateCallbackAddresses: merchant.privateCallbackAddresses ?? [] })
    toast.success('商户状态已更新')
    await load()
  })
}
function rotate(merchant: Merchant) {
  confirmChange('重置商户密钥', `确认重置“${merchant.name}”的密钥？外部平台须同步新密钥；已有订单的通知仍使用下单时的密钥。`, async () => {
    issued.value = await api.rotateKey(merchant.pid)
    keyVisible.value = true
  })
}
watch(keyVisible, visible => { if (!visible) issued.value = null })
onMounted(load)
onBeforeUnmount(() => { loadId++; issued.value = null })
</script>

<template>
  <div class="h-full min-h-0">
    <YdTablePageLayout title="易支付商户">
      <template #actions><YdButton v-if="can(sdk, 'create')" @click="openEditor(null)">新增商户</YdButton></template>
      <template #search>
        <YdListToolbar v-model:keyword="keyword" placeholder="商户名称 / PID" @search="filter" @clear="reset">
          <template #actions><YdButton variant="outline" :disabled="loading" @click="reset">重置</YdButton><YdButton :disabled="loading" @click="filter">筛选</YdButton></template>
        </YdListToolbar>
      </template>
      <template #table>
        <YdAlert v-if="error && rows.length" variant="destructive" :description="error" />
        <YdLoadingOverlay :loading="loading || changing" class="min-h-48">
          <YdResult v-if="error && !rows.length" status="error" title="商户加载失败" :description="error"><template #action><YdButton variant="outline" @click="load">重新加载</YdButton></template></YdResult>
          <YdResponsiveEnhancedTable v-else row-key="pid" :empty-text="appliedKeyword ? '没有匹配的商户，请调整筛选条件' : '暂无商户，创建商户后配置外部平台'" table-class="min-w-[1050px]" :columns="columns" :data="rows" :actions="rowActions" :show-actions="rowActions.length > 0" :status-column="statusColumn" :column-visibility="false" :sortable="false" border stripe>
            <template #empty><YdEmpty v-if="!loading" :title="appliedKeyword ? '没有匹配的商户' : '暂无商户'" :description="appliedKeyword ? '调整筛选条件后重试' : '创建商户后配置外部平台'" /></template>
            <template #cell-callbackOrigins="{ row }"><span class="break-all">{{ row.original.callbackOrigins.join('、') }}</span></template>
            <template #cell-privateCallbackAddresses="{ row }">{{ row.original.privateCallbackAddresses?.join('、') || '仅公网' }}</template>
            <template #cell-createdAt="{ row }">{{ time(row.original.createdAt) }}</template>
          </YdResponsiveEnhancedTable>
        </YdLoadingOverlay>
      </template>
      <template #footer><YdPagination v-model:page="pager.page" v-model:size="pager.size" :total="pager.total" @page-change="load" @size-change="pager.page = 1; load()" /></template>
    </YdTablePageLayout>
    <YdModal v-model="editorVisible" :title="editing ? '编辑商户' : '新增商户'" show-cancel-button confirm-button-text="保存" :confirm-button-loading="saving" :before-close="beforeEditorClose" :close-on-click-overlay="!saving" :close-on-press-escape="!saving" @closed="clearEditor">
      <YdAlert v-if="formError" variant="destructive" :description="formError" class="mb-4" />
      <YdForm ref="formRef" :model="form" :disabled="saving" layout="vertical">
        <YdFormItem field="name" label="商户名称" :rules="[{ required: true, message: '请填写商户名称' }, { match: /\S/, message: '商户名称不能只有空格' }]"><template #default="{ fieldProps }"><YdInput v-model="form.name" v-bind="fieldProps" :maxlength="100" placeholder="外部平台名称" /></template></YdFormItem>
        <YdFormItem field="origins" label="允许的回调来源" :rules="[{ required: true, message: '请填写允许的回调来源' }]" extra="每行一个协议与域名；只允许 HTTP/HTTPS 标准端口。"><template #default="{ fieldProps }"><YdTextarea v-model="form.origins" v-bind="fieldProps" placeholder="https://shop.example.com" /></template></YdFormItem>
        <YdFormItem field="privateAddresses" label="可信内网回调 IP（可选）" extra="仅在回调域名解析到自有内网服务器时填写，每行一个具体 IP。只对本商户已登记的回调来源生效；不允许网段、回环或元数据地址。"><template #default="{ fieldProps }"><YdTextarea v-model="form.privateAddresses" v-bind="fieldProps" placeholder="默认仅允许公网，内网部署时由管理员登记" /></template></YdFormItem>
        <YdFormItem v-if="!editing" field="enabled" label="启用商户"><YdSwitch v-model="form.enabled" /></YdFormItem>
      </YdForm>
    </YdModal>
    <YdModal v-model="keyVisible" title="保存商户接入凭据">
      <div v-if="issued" class="flex flex-col gap-4">
        <YdAlert title="密钥仅显示一次" description="将 PID 与密钥保存到外部平台的支付配置中。关闭后无法再次查看，可在商户列表重置。" />
        <p>商户 PID：<code>{{ issued.merchant.pid }}</code> <YdCopyButton :text="issued.merchant.pid" label="复制 PID" /></p>
        <code class="break-all select-all">{{ issued.key }}</code><YdCopyButton :text="issued.key" label="复制商户密钥" />
      </div>
    </YdModal>
  </div>
</template>
