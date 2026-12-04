<script setup lang="ts">
import {
  YdAlert,
  YdButton,
  YdDrawer,
  YdEmpty,
  YdInput,
  YdPageHeader,
  YdResponsiveTable,
  YdSelect,
  YdSwitch,
  YdTextarea,
  useYdModal,
  useYdToast,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { onMounted, ref, watch } from 'vue'
import { createQqRobotApi } from '../api/qqrobot-api'
import { emptySchedule, type ConnectionOption, type ScheduledMessage } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createQqRobotApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const rows = ref<ScheduledMessage[]>([])
const connections = ref<ConnectionOption[]>([])
const groupOptions = ref<{ label: string, value: string }[]>([])
const loading = ref(false)
const loadError = ref('')
const saving = ref(false)
const running = ref('')
const editorOpen = ref(false)
const draft = ref<ScheduledMessage>(emptySchedule())
let groupRequest = 0

const presets = [
  { label: '每天 20:00', value: '0 20 * * *' },
  { label: '工作日 09:00', value: '0 9 * * 1-5' },
  { label: '每周六 19:30', value: '30 19 * * 6' },
  { label: '每小时整点', value: '0 * * * *' },
]

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    rows.value = (await api.schedules()).records
  }
  catch (error) {
    loadError.value = String((error as Error)?.message ?? '加载定时消息失败')
  }
  finally {
    loading.value = false
  }
}

watch(() => draft.value.connectionId, async (id) => {
  const request = ++groupRequest
  groupOptions.value = []
  if (!id) return
  try {
    const result = await api.availableGroups(id)
    if (request === groupRequest) groupOptions.value = result.map(item => ({ label: item.name || item.id, value: item.id }))
  }
  catch {
    if (request === groupRequest) groupOptions.value = []
  }
})

function openCreate() {
  draft.value = { ...emptySchedule(), connectionId: connections.value[0]?.id ?? '' }
  editorOpen.value = true
}

function openEdit(row: ScheduledMessage) {
  draft.value = { ...emptySchedule(), ...row }
  editorOpen.value = true
}

async function save() {
  if (saving.value) return
  saving.value = true
  try {
    await api.saveSchedule(draft.value)
    toast.success('定时消息已保存')
    editorOpen.value = false
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '保存失败'))
  }
  finally {
    saving.value = false
  }
}

async function remove(row: ScheduledMessage) {
  const confirmed = await modal.confirm({ title: '删除定时消息', content: `确定删除「${row.name}」吗？`, confirmButtonText: '删除' })
  if (!confirmed) return
  try {
    await api.deleteSchedule(row.id)
    toast.success('已删除')
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '删除失败'))
  }
}

async function runNow(row: ScheduledMessage) {
  running.value = row.id
  try {
    const result = await api.runSchedule(row.id)
    if (result.delivered) toast.success('已试发到群')
    else toast.error('试发失败，请检查机器人连接与群号')
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '试发失败'))
  }
  finally {
    running.value = ''
  }
}

function when(value: string) {
  return value ? new Date(value).toLocaleString() : '—'
}

onMounted(async () => {
  try {
    connections.value = await api.connections()
  }
  catch {
    connections.value = []
  }
  await load()
})
</script>

<template>
  <div class="qqrobot-page">
    <YdPageHeader title="定时消息" description="按 cron 表达式定时向群发送公告，例如开服提醒、活动预告" />
    <div class="qqrobot-body">
      <div class="qqrobot-toolbar">
        <div class="qqrobot-toolbar-info">
          <strong>定时任务</strong>
          <span class="qqrobot-muted">共 {{ rows.length }} 条；同一分钟只发送一次</span>
        </div>
        <div class="qqrobot-toolbar-actions">
          <YdButton variant="outline" :disabled="loading" @click="load">刷新</YdButton>
          <YdButton @click="openCreate">新增定时消息</YdButton>
        </div>
      </div>
      <YdAlert v-if="loadError" variant="destructive" title="定时消息加载失败" :description="loadError" />
      <YdEmpty v-if="!rows.length && !loading && !loadError" description="还没有定时消息。">
        <YdButton @click="openCreate">新增定时消息</YdButton>
      </YdEmpty>
      <YdResponsiveTable v-else :columns="[{ accessorKey: 'name', header: '名称' }, { accessorKey: 'cron', header: '时间' }, { id: 'target', header: '目标群' }, { id: 'state', header: '状态' }, { id: 'actions', header: '管理' }]" :data="rows" row-key="id" :loading="loading">
        <template #cell-target="{ row }">{{ row.original.groupId || '—' }}</template>
        <template #cell-state="{ row }">{{ row.original.enabled ? `下次 ${when(row.original.nextRunAt)}` : '停用' }}<br><span class="qqrobot-muted">{{ row.original.lastResult || '尚未发送' }} {{ row.original.lastRunAt ? when(row.original.lastRunAt) : '' }}</span></template>
        <template #cell-actions="{ row }"><div class="qqrobot-group-actions"><YdButton variant="outline" size="sm" @click="openEdit(row.original)">编辑</YdButton><YdButton variant="outline" size="sm" :loading="running === row.original.id" @click="runNow(row.original)">试发</YdButton><YdButton variant="ghost" size="sm" @click="remove(row.original)">删除</YdButton></div></template>
        <template #card="{ row }"><div class="qqrobot-binding-card"><strong>{{ row.name }}</strong><span class="qqrobot-muted">{{ row.cron }} · {{ row.groupId }} · {{ row.enabled ? '启用' : '停用' }}</span><div class="qqrobot-group-actions"><YdButton size="sm" variant="outline" @click="openEdit(row)">编辑</YdButton><YdButton size="sm" variant="outline" @click="runNow(row)">试发</YdButton><YdButton size="sm" variant="ghost" @click="remove(row)">删除</YdButton></div></div></template>
      </YdResponsiveTable>
    </div>

    <YdDrawer v-model="editorOpen" :title="draft.id ? `编辑：${draft.name}` : '新增定时消息'">
      <div class="qqrobot-grid">
        <label class="qqrobot-field qqrobot-wide"><span>名称</span><YdInput v-model="draft.name" /></label>
        <label class="qqrobot-field qqrobot-switch"><span>启用</span><YdSwitch v-model="draft.enabled" /></label>
        <label class="qqrobot-field"><span>机器人连接</span><YdSelect v-model="draft.connectionId" :options="connections.map(item => ({ label: item.name, value: item.id }))" /></label>
        <label class="qqrobot-field"><span>目标群</span><YdSelect v-if="groupOptions.length" v-model="draft.groupId" :options="groupOptions" /><YdInput v-else v-model="draft.groupId" placeholder="群号或群 OpenID" /></label>
        <label class="qqrobot-field"><span>cron 表达式（分 时 日 月 周）</span><YdInput v-model="draft.cron" /></label>
        <label class="qqrobot-field"><span>常用时间</span><YdSelect v-model="draft.cron" :options="presets" /></label>
        <label class="qqrobot-field"><span>时区</span><YdInput v-model="draft.timezone" /></label>
        <label class="qqrobot-field qqrobot-wide"><span>消息（#date / #time / #weekday / #group）</span><YdTextarea v-model="draft.message" :rows="5" /><small class="qqrobot-muted">QQ 官方机器人对主动群消息有频率限制，建议低频使用。</small></label>
      </div>
      <template #footer>
        <div class="qqrobot-drawer-actions">
          <YdButton variant="outline" @click="editorOpen = false">取消</YdButton>
          <YdButton :loading="saving" @click="save">保存</YdButton>
        </div>
      </template>
    </YdDrawer>
  </div>
</template>
