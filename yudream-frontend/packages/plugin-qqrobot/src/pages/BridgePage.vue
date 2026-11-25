<script setup lang="ts">
import {
  YdAlert,
  useYdModal,
  YdButton,
  YdCopyButton,
  YdSelect,
  YdEmpty,
  YdInput,
  YdLoadingOverlay,
  YdPageHeader,
  useYdToast,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onMounted, ref } from 'vue'
import { createQqRobotApi } from '../api/qqrobot-api'
import type { BridgeServer, BridgeState, QqRobotNotice } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createQqRobotApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const loadError = ref('')
const loaded = ref(false)
const rotating = ref(false)
const kicking = ref('')
const loading = ref(true)
const state = ref<BridgeState>({ servers: [], token: '', pendingBindings: 0 })
const kickMessage = ref('请先绑定社交账号')
const notices = ref<QqRobotNotice[]>([])
const newServer = '__new__'
const selected = ref(newServer)
const serverName = ref('')
const issued = ref<{ id: string, name: string, token: string } | null>(null)
const choices = ref<{ value: string, label: string }[]>([])
const showToken = ref(false)
const noticesError = ref('')
const noticesOpen = ref(false)
const kickTarget = ref<Record<string, string>>({})

const servers = computed(() => state.value.servers ?? [])
const dedupedNotices = computed(() => {
  const seen = new Map<string, QqRobotNotice>()
  for (const notice of notices.value) {
    const key = `${notice.title}|${notice.message}`
    const current = seen.get(key)
    if (!current || new Date(notice.createdAt) > new Date(current.createdAt))
      seen.set(key, notice)
  }
  return Array.from(seen.values()).slice(0, 6)
})

async function loadNotices() {
  noticesError.value = ''
  try {
    notices.value = (await api.notices()).notices ?? []
  } catch (error) {
    noticesError.value = String((error as Error)?.message ?? '通知加载失败')
  }
}

async function load() {
  showToken.value = false
  loading.value = true
  loaded.value = false
  loadError.value = ''
  try {
    const [bridge, catalog] = await Promise.all([api.bridge(), api.servers()])
    state.value = bridge
    const options = new Map([...catalog.servers, ...(bridge.registered ?? [])].map(row => [row.id, row.name || row.id]))
    choices.value = [...options].map(([value, label]) => ({ value, label }))
    loaded.value = true
    await loadNotices()
  }
  catch (error) {
    loadError.value = String((error as Error)?.message ?? '加载桥接状态失败')
  }
  finally {
    loading.value = false
  }
}

async function rotate() {
  if (!loaded.value || rotating.value) return
  const id = selected.value === newServer ? '' : selected.value
  const name = id ? choices.value.find(row => row.value === id)?.label : serverName.value.trim()
  if (!name) { toast.error('请输入服务器名称'); return }
  if (state.value.registered?.some(row => row.id === id) && !await modal.confirm({
    title: '轮换本服令牌', content: '当前令牌将失效，请同步更新此服务器的插件配置。', confirmButtonText: '轮换',
  })) return
  rotating.value = true
  try {
    const result = await api.rotateToken(id, name)
    issued.value = result
    selected.value = result.id
    serverName.value = ''
    await load()
    toast.success('已生成本服令牌，请复制到对应服务端')
    await loadNotices()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '轮换失败'))
  } finally { rotating.value = false }
}

async function kick(server: BridgeServer) {
  if (kicking.value) return
  const player = (kickTarget.value[server.sessionId] ?? '').trim()
  if (!player) {
    toast.error('请输入玩家名')
    return
  }
  if (!await modal.confirm({ title: '踢出玩家', content: `从 ${server.serverName} 踢出 ${player}？`, confirmButtonText: '踢出玩家' })) return
  kicking.value = server.sessionId
  try {
    const result = await api.kick(server.serverId, player, kickMessage.value)
    toast[result.sent ? 'success' : 'error'](result.sent ? '已发送踢出指令' : '服务器未连接')
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '发送失败'))
  } finally { kicking.value = '' }
}

function relative(value: string) {
  const seconds = Math.max(0, Math.round((Date.now() - new Date(value).getTime()) / 1000))
  if (seconds < 60) return `${seconds} 秒前`
  if (seconds < 3600) return `${Math.floor(seconds / 60)} 分钟前`
  return `${Math.floor(seconds / 3600)} 小时前`
}

onMounted(load)
</script>

<template>
  <div class="qqrobot-page">
    <YdPageHeader title="服务端桥接" description="Minecraft 服务端通过 WebSocket 连入后台；令牌仅在本页展示">
    </YdPageHeader>
    <div class="qqrobot-body">
      <div class="qqrobot-toolbar">
        <div class="qqrobot-toolbar-info">
          <strong>桥接连接</strong>
          <span class="qqrobot-muted">{{ servers.length }} 个服务端在线 · {{ state.pendingBindings }} 个待领取绑定码</span>
        </div>
        <div class="qqrobot-toolbar-actions">
          <YdButton variant="outline" :disabled="rotating || loading" @click="load">刷新</YdButton>

        </div>
      </div>
      <YdAlert v-if="loadError" variant="destructive" title="桥接状态加载失败" :description="loadError" />
      <YdAlert v-if="noticesError" title="通知加载失败" :description="noticesError" />
      <YdLoadingOverlay :loading="loading">
        <div v-if="dedupedNotices.length" class="qqrobot-notice">
          <YdButton variant="ghost" class="qqrobot-notice-head" @click="noticesOpen = !noticesOpen">
            <span class="qqrobot-notice-dot" />
            <strong>{{ dedupedNotices[0].title }}</strong>
            <span class="qqrobot-muted">{{ dedupedNotices[0].message }}</span>
            <span class="qqrobot-notice-more">
              {{ dedupedNotices.length > 1 ? `共 ${dedupedNotices.length} 条` : '' }}
              {{ noticesOpen ? '收起' : '查看' }}
            </span>
          </YdButton>
          <div v-if="noticesOpen" class="qqrobot-notice-list">
            <div v-for="notice in dedupedNotices" :key="notice.id" class="qqrobot-notice-item">
              <strong>{{ notice.title }}</strong>
              <span class="qqrobot-muted">{{ relative(notice.createdAt) }}</span>
              <p class="qqrobot-muted">{{ notice.message }}</p>
            </div>
          </div>
        </div>
        <section class="qqrobot-doc-section">
          <header><h3>服务器令牌</h3><p>每台服务器使用独立令牌，新令牌仅在生成后显示一次。</p></header>
          <div class="qqrobot-toolbar-actions">
            <YdSelect v-model="selected" :disabled="rotating" aria-label="选择服务器" :options="[...choices, { label: '新增服务器', value: newServer }]" @update:model-value="issued = null; showToken = false" />
            <YdInput v-if="selected === newServer" v-model="serverName" placeholder="服务器名称" />
            <YdButton :disabled="!loaded || loading || (selected === newServer && !serverName.trim())" :loading="rotating" @click="rotate">{{ state.registered?.some(row => row.id === selected) ? '轮换本服令牌' : '生成本服令牌' }}</YdButton>
          </div>
          <div v-if="issued && issued.id === selected">
            <p>{{ issued.name }} · 服务器 ID <code>{{ issued.id }}</code> <YdCopyButton :text="issued.id" /></p>
            <code>{{ showToken ? issued.token : '••••••••••••' }}</code>
            <YdButton variant="ghost" @click="showToken = !showToken">{{ showToken ? '隐藏令牌' : '显示令牌' }}</YdButton>
            <YdCopyButton :text="issued.token" />
          </div>
        </section>
        <div v-if="!servers.length" class="qqrobot-empty">
          <YdEmpty description="还没有服务端连入。把令牌填入服务端 config.yml 后重启，连接会显示在这里。" />
        </div>
        <div v-else class="qqrobot-bridge-list">
          <article v-for="server in servers" :key="server.sessionId" class="qqrobot-bridge-card">
            <div class="qqrobot-bridge-head">
              <div>
                <h3>{{ server.serverName }}</h3>
                <span class="qqrobot-muted">{{ server.serverId }} · {{ relative(server.lastSeen) }}</span>
              </div>
              <span class="qqrobot-chip on">已连接</span>
            </div>
            <div class="qqrobot-bridge-stats">
              <div><strong>{{ server.online ?? 0 }}/{{ server.max ?? 0 }}</strong><span>在线</span></div>
              <div><strong>{{ server.tps ?? '-' }}</strong><span>TPS</span></div>
              <div><strong>{{ server.packTextures ?? 0 }}</strong><span>纹理</span></div>
            </div>
            <div class="qqrobot-bridge-kick">
              <YdInput :model-value="kickTarget[server.sessionId] ?? ''" placeholder="玩家名"
                @update:model-value="kickTarget = { ...kickTarget, [server.sessionId]: String($event ?? '') }" />
              <YdInput v-model="kickMessage" placeholder="踢出原因" />
              <YdButton variant="outline" size="sm" :loading="kicking === server.sessionId" :disabled="Boolean(kicking)" @click="kick(server)">踢出</YdButton>
            </div>
          </article>
        </div>
      </YdLoadingOverlay>
    </div>
  </div>
</template>
