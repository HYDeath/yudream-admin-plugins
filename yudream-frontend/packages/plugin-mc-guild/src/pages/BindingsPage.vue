<script setup lang="ts">
import { YdAlert, YdButton, YdInput, YdLoadingOverlay, YdPageHeader, YdPageMain, YdPagination, YdResponsiveEnhancedTable, YdSelect, YdTag } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { TableColumn } from '@yudream/components'
import type { AdminBindingView } from '../types'
import { onMounted, ref } from 'vue'
import { createMcGuildApi, formatTime } from '../api/mc-guild-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()

const api = createMcGuildApi(props.sdk)
const loading = ref(false)
const busy = ref('')
const error = ref('')
const message = ref('')
const status = ref('PENDING')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const records = ref<AdminBindingView[]>([])
const bindUserId = ref('')
const bindUuid = ref('')

const statusOptions = [
  { value: 'PENDING', label: '待审核' },
  { value: 'APPROVED', label: '已通过' },
  { value: 'REJECTED', label: '已驳回' },
  { value: '', label: '全部' },
]

const columns: TableColumn<AdminBindingView>[] = [
  { accessorKey: 'userId', header: '站点用户 ID', width: 180 },
  { accessorKey: 'playerUuid', header: 'Minecraft UUID', width: 320 },
  { accessorKey: 'playerName', header: '玩家名', width: 160 },
  { id: 'status', header: '状态', width: 110 },
  { accessorKey: 'guildId', header: '归属公会', width: 180 },
  { id: 'requestedAt', header: '申请时间', width: 170 },
  { id: 'actions', header: '操作', width: 200 },
]

async function load() {
  loading.value = true
  error.value = ''
  try {
    const result = await api.admin.bindings({ status: status.value, page: page.value, size: size.value })
    records.value = result.records
    total.value = result.total
  } catch (e) {
    error.value = e instanceof Error ? e.message : '绑定列表加载失败'
  } finally {
    loading.value = false
  }
}

async function act(action: 'approve' | 'reject', userId: string) {
  busy.value = `${action}:${userId}`
  error.value = ''
  message.value = ''
  try {
    if (action === 'approve') {
      await api.admin.approve(userId)
      message.value = '已通过该绑定。'
    } else {
      await api.admin.reject(userId)
      message.value = '已驳回该绑定。'
    }
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '操作失败'
  } finally {
    busy.value = ''
  }
}

async function manualBind() {
  if (!bindUserId.value.trim() || !bindUuid.value.trim()) {
    error.value = '请填写站点用户 ID 与 Minecraft UUID'
    return
  }
  busy.value = 'bind'
  error.value = ''
  message.value = ''
  try {
    await api.admin.bind(bindUserId.value.trim(), bindUuid.value.trim())
    message.value = '已直接绑定（已通过）。'
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '绑定失败'
  } finally {
    busy.value = ''
  }
}

function onPageChange(value: number) {
  page.value = value
  void load()
}

function onStatusChange() {
  page.value = 1
  void load()
}

onMounted(load)
</script>

<template>
  <YdPageHeader
    title="UUID 绑定"
    description="玩家提交的 UUID 绑定需要审核后才能上传公会 LOGO。审核前请先核对玩家名与 UUID 属于同一人（可对照公会详情里的成员名单）。"
  />

  <YdPageMain>
    <YdLoadingOverlay :loading="loading">
      <div class="mcg-page">
        <YdAlert v-if="error" type="error">{{ error }}</YdAlert>
        <YdAlert v-if="message" type="success">{{ message }}</YdAlert>

        <div class="mcg-toolbar">
          <YdSelect v-model="status" :options="statusOptions" @change="onStatusChange" />
          <div class="mcg-toolbar__actions">
            <YdButton :loading="loading" @click="load">刷新</YdButton>
          </div>
        </div>

        <YdResponsiveEnhancedTable
          row-key="userId"
          table-root-class="rounded-lg overflow-hidden"
          table-class="min-w-[1080px]"
          border
          stripe
          :columns="columns"
          :data="records"
          empty-text="没有符合条件的绑定申请。"
        >
          <template #cell-status="{ row }">
            <YdTag :color="row.original.status === 'APPROVED' ? 'green' : row.original.status === 'REJECTED' ? 'red' : 'orange'">
              {{ row.original.statusLabel }}
            </YdTag>
          </template>
          <template #cell-requestedAt="{ row }">{{ formatTime(row.original.requestedAt) }}</template>
          <template #cell-actions="{ row }">
            <div class="flex gap-2">
              <YdButton
                size="sm"
                type="primary"
                :disabled="row.original.status === 'APPROVED'"
                :loading="busy === `approve:${row.original.userId}`"
                @click="act('approve', row.original.userId)"
              >
                通过
              </YdButton>
              <YdButton
                size="sm"
                status="danger"
                :disabled="row.original.status === 'REJECTED'"
                :loading="busy === `reject:${row.original.userId}`"
                @click="act('reject', row.original.userId)"
              >
                驳回
              </YdButton>
            </div>
          </template>
        </YdResponsiveEnhancedTable>

        <YdPagination v-model:page="page" v-model:size="size" :total="total" @page-change="onPageChange" @size-change="onStatusChange" />

        <section class="mcg-section">
          <h3 class="mcg-section-title">直接绑定</h3>
          <p class="mcg-hint">用于玩家无法自助通过审核的场景：输入站点用户 ID 与 Minecraft UUID，直接写入通过状态。</p>
          <div class="mcg-toolbar">
            <YdInput v-model="bindUserId" allow-clear placeholder="站点用户 ID" />
            <YdInput v-model="bindUuid" allow-clear placeholder="Minecraft UUID" />
            <div class="mcg-toolbar__actions">
              <YdButton type="primary" :loading="busy === 'bind'" @click="manualBind">直接绑定</YdButton>
            </div>
          </div>
        </section>
      </div>
    </YdLoadingOverlay>
  </YdPageMain>
</template>
