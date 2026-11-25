<script setup lang="ts">
import type { TableColumn } from '@yudream/components'
import {
  YdAlert,
  YdButton,
  YdInput,
  YdPageHeader,
  YdPagination,
  YdResponsiveTable,
  YdSwitch,
  YdSelect,
  useYdToast,
  useYdModal,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { createQqRobotApi } from '../api/qqrobot-api'
import type { BindingRecord, PendingCode } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createQqRobotApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const unbinding = ref('')

const records = ref<BindingRecord[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const keyword = ref('')
const serverId = ref('')
const allServers = '__all_servers__'
const serverOptions = ref([{ label: '全部服务器', value: allServers }])
async function loadServers() {
  try {
    const data = await api.servers()
    serverOptions.value = [{ label: '全部服务器', value: allServers }, ...data.servers.map(row => ({ label: row.name || row.id, value: row.id }))]
  } catch {
    toast.error('服务器列表加载失败')
  }
}
const needsVerification = ref(false)
const loading = ref(false)
const error = ref('')
const issuing = ref(false)
const issuingPlayer = ref('')
const issued = ref<PendingCode | null>(null)

const columns: TableColumn<BindingRecord>[] = [
  { accessorKey: 'playerName', header: '游戏角色' },
  { accessorKey: 'socialName', header: '社交昵称' },
  { accessorKey: 'socialId', header: '社交账号' },
  { accessorKey: 'playerUuid', header: '游戏 UUID' },
  { accessorKey: 'serverId', header: '服务器' },
  { accessorKey: 'boundAt', header: '绑定时间' },
  { id: 'actions', header: '管理' },
]

const keywordHint = computed(() => needsVerification.value ? '待验证 UUID' : keyword.value || serverId.value ? '已筛选' : '全部绑定')

function errorMessage(value: unknown) {
  const text = String((value as Error)?.message ?? value ?? '')
  return text || '请求失败'
}

let listRequest = 0

async function load() {
  const request = ++listRequest
  loading.value = true
  error.value = ''
  try {
    const result = await api.bindings(page.value, size.value, keyword.value.trim(), needsVerification.value, serverId.value.trim())
    if (request !== listRequest) return
    records.value = result.records
    total.value = result.total
    const last = Math.max(1, Math.ceil(result.total / size.value))
    if (page.value > last) { page.value = last; await load() }
  }
  catch (exception) {
    if (request !== listRequest) return
    error.value = errorMessage(exception)
  }
  finally {
    if (request === listRequest) loading.value = false
  }
}

async function issue() {
  if (issuing.value) return
  const player = issuingPlayer.value.trim()
  if (!player) {
    toast.error('请填写游戏角色名')
    return
  }
  issued.value = null
  issuing.value = true
  try {
    issued.value = await api.issueBindingCode(player)
    toast.success(`已生成 ${player} 的绑定码`)
    issuingPlayer.value = ''
  }
  catch (exception) {
    toast.error(errorMessage(exception))
  }
  finally {
    issuing.value = false
  }
}

async function unbind(row: BindingRecord) {
  if (unbinding.value) return
  if (!await modal.confirm({ title: '解除游戏绑定', content: `解除 ${row.socialId} 与 ${row.playerName} 的绑定？`, confirmButtonText: '解除绑定' })) return
  unbinding.value = row.id
  try {
    await api.deleteBinding(row.socialId, row.playerName)
    toast.success(`已解除 ${row.playerName} 的绑定`)
    await load()
  }
  catch (exception) {
    toast.error(errorMessage(exception))
  } finally {
    unbinding.value = ''
  }
}

function relative(value?: string) {
  if (!value)
    return '-'
  const time = new Date(value)
  if (Number.isNaN(time.getTime()))
    return value
  return time.toLocaleString('zh-CN', { hour12: false })
}

const now = ref(Date.now())
let expiryTimer: ReturnType<typeof setInterval> | undefined
watch(issued, code => {
  clearInterval(expiryTimer)
  now.value = Date.now()
  if (!code) return
  const expiry = Date.parse(code.expiresAt)
  if (expiry > now.value) {
    expiryTimer = setInterval(() => {
      now.value = Date.now()
      if (now.value >= expiry) clearInterval(expiryTimer)
    }, 1000)
  }
})
onBeforeUnmount(() => clearInterval(expiryTimer))

function expiresIn(value?: string) {
  if (!value)
    return ''
  const seconds = Math.max(0, Math.round((new Date(value).getTime() - now.value) / 1000))
  if (seconds <= 0)
    return '已过期'
  if (seconds < 60)
    return `${seconds} 秒后过期`
  return `${Math.ceil(seconds / 60)} 分钟后过期`
}

function resetSearch() {
  keyword.value = ''
  serverId.value = ''
  needsVerification.value = false
  page.value = 1
  load()
}

onMounted(() => { void load(); void loadServers() })
</script>

<template>
  <div class="qqrobot-page">
    <YdPageHeader title="绑定管理" description="查看社交账号与游戏角色的绑定关系，或为指定角色直接签发绑定码">

    </YdPageHeader>
    <div class="qqrobot-body">
      <YdAlert v-if="error" variant="destructive" title="加载失败" :description="error" />



      <section class="qqrobot-doc-section">
        <header class="qqrobot-cmd-section-head">
          <div>
            <h3>绑定关系 <span class="qqrobot-count">{{ total }} 条 · {{ keywordHint }}</span></h3>
            <p>解绑会撤销强制绑定服的准入。缺少 UUID 的旧记录可在确认角色归属后重新验证。</p>
          </div>
        </header>
      <div class="qqrobot-toolbar-actions">
        <YdInput v-model="keyword" class="qqrobot-search" placeholder="搜索 QQ、玩家或 UUID" @keyup.enter="page = 1; load()" />
        <YdSelect :model-value="serverId || allServers" :options="serverOptions" aria-label="筛选服务器" @update:model-value="serverId = $event === allServers ? '' : String($event); page = 1; load()" />
        <label class="qqrobot-inline"><YdSwitch v-model="needsVerification" />只看待验证</label>
        <YdButton variant="outline" @click="page = 1; load()">筛选</YdButton>
        <YdButton v-if="keyword || serverId || needsVerification" variant="ghost" @click="resetSearch">清除</YdButton>
      </div>
        <YdResponsiveTable :columns="columns" :data="records" row-key="id" :loading="loading"
          empty-text="还没有绑定记录。玩家在 QQ 里完成绑定后会出现在这里。">
          <template #cell-serverId="{ row }">
            <span class="qqrobot-muted">{{ row.original?.serverId || '不限' }}</span>
          </template>
          <template #cell-playerUuid="{ row }">
            <span class="qqrobot-muted">{{ row.original?.playerUuid || '待验证' }}</span>
          </template>
          <template #cell-boundAt="{ row }">
            <span class="qqrobot-muted">{{ relative(row.original?.boundAt) }}</span>
          </template>
          <template #cell-actions="{ row }">
            <YdButton size="sm" variant="outline" class="qqrobot-danger"
              :disabled="Boolean(unbinding)" :loading="unbinding === row.original.id" @click="unbind(row.original)">解绑</YdButton>
          </template>
          <template #card="{ row }">
            <div class="qqrobot-binding-card">
              <strong>{{ row?.playerName }}</strong>
              <span class="qqrobot-muted">{{ row?.socialName || row?.socialId }}</span>
              <span class="qqrobot-muted">{{ row?.playerUuid || '待验证 UUID' }}</span>
              <span class="qqrobot-muted">{{ relative(row?.boundAt) }}</span>
              <YdButton size="sm" variant="outline" class="qqrobot-danger"
                :disabled="Boolean(unbinding)" :loading="unbinding === row.id" @click="unbind(row)">解绑</YdButton>
            </div>
          </template>
        </YdResponsiveTable>
        <div v-if="total > size" class="qqrobot-pager">
          <YdPagination v-model:page="page" v-model:size="size" :total="total" :sizes="[10, 20, 50]"
            @page-change="load" @size-change="load" />
        </div>
      </section>

      <section class="qqrobot-doc-section">
        <header class="qqrobot-cmd-section-head">
          <div>
            <h3>直接签发绑定码</h3>
            <p>给指定游戏角色生成一次性验证码，玩家在 QQ 私聊或群聊发送该验证码即可完成绑定。</p>
          </div>
        </header>
        <div class="qqrobot-inline qqrobot-issue-row">
          <YdInput v-model="issuingPlayer" placeholder="游戏角色名，例如 Steve" @keyup.enter="issue" />
          <YdButton :loading="issuing" @click="issue">生成绑定码</YdButton>
        </div>
        <div v-if="issued" class="qqrobot-issue-result">
          <span class="qqrobot-muted">绑定码</span>
          <code>{{ issued.code }}</code>
          <span class="qqrobot-chip ghost">{{ expiresIn(issued.expiresAt) }}</span>
        </div>
      </section>
    </div>
  </div>
</template>
