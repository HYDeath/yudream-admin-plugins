<script setup lang="ts">
import { YdAlert, YdButton, YdCard, YdLoadingOverlay, YdPageHeader, YdPageMain, YdStat, YdStats } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AdminOverview } from '../types'
import { onMounted, ref } from 'vue'
import { createMcGuildApi, formatNumber, formatTime } from '../api/mc-guild-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()

const api = createMcGuildApi(props.sdk)
const loading = ref(false)
const busy = ref('')
const error = ref('')
const message = ref('')
const overview = ref<AdminOverview | null>(null)
const pushJson = ref('')

async function load() {
  loading.value = true
  error.value = ''
  try {
    overview.value = await api.admin.overview()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '概览加载失败'
  } finally {
    loading.value = false
  }
}

async function pull() {
  busy.value = 'pull'
  error.value = ''
  message.value = ''
  try {
    const result = await api.admin.pull()
    message.value = result.message
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '同步失败'
    await load()
  } finally {
    busy.value = ''
  }
}

async function onPickFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) {
    return
  }
  busy.value = 'upload'
  error.value = ''
  message.value = ''
  try {
    const result = await api.admin.upload(file)
    message.value = result.message
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '上传同步失败'
    await load()
  } finally {
    busy.value = ''
    input.value = ''
  }
}

async function push() {
  if (!pushJson.value.trim()) {
    error.value = '请先粘贴公会数据导出 JSON'
    return
  }
  busy.value = 'push'
  error.value = ''
  message.value = ''
  try {
    const result = await api.admin.push(pushJson.value)
    message.value = result.message
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '推送同步失败'
    await load()
  } finally {
    busy.value = ''
  }
}

onMounted(load)
</script>

<template>
  <YdPageHeader
    title="数据同步"
    description="把 PlayerGuild 的公会导出数据同步到本站。支持按配置地址定时拉取、立即拉取、上传导出文件，或直接粘贴 JSON 推送。"
  />

  <YdPageMain>
    <YdLoadingOverlay :loading="loading">
      <div class="mcg-page">
        <YdAlert v-if="error" type="error">{{ error }}</YdAlert>
        <YdAlert v-if="message" type="success">{{ message }}</YdAlert>
        <YdAlert v-if="overview && !overview.lastSyncOk" type="warning">
          上次同步失败：{{ overview.lastSyncMessage || '原因未知' }}
        </YdAlert>

        <YdStats>
          <YdStat title="公会数" :value="formatNumber(overview?.guildCount ?? 0)" description="本次快照" />
          <YdStat title="成员记录" :value="formatNumber(overview?.memberCount ?? 0)" description="全部公会合计" />
          <YdStat title="最后同步" :value="formatTime(overview?.lastSyncedAt)" :description="overview?.lastSyncSource || '尚未同步'" />
          <YdStat title="待审核绑定" :value="formatNumber(overview?.pendingBindings ?? 0)" :description="`已通过 ${formatNumber(overview?.approvedBindings ?? 0)}`" />
        </YdStats>

        <YdCard>
          <div class="mcg-section">
            <h3 class="mcg-section-title">从配置地址拉取</h3>
            <p class="mcg-hint">
              当前地址：{{ overview?.configuredSourceUrl || '未配置（到「公会设置」填写导出地址）' }}；
              同步周期：{{ overview?.syncIntervalMinutes ? `每 ${overview.syncIntervalMinutes} 分钟` : '未开启定时同步' }}。
            </p>
            <div class="mcg-toolbar__actions">
              <YdButton type="primary" :loading="busy === 'pull'" @click="pull">立即同步</YdButton>
              <YdButton :loading="loading" @click="load">刷新状态</YdButton>
            </div>
          </div>
        </YdCard>

        <YdCard>
          <div class="mcg-section">
            <h3 class="mcg-section-title">上传导出文件</h3>
            <p class="mcg-hint">
              支持 JSON 数组 <code>[{"id": "...", "name": "...", "members": [...]}]</code>，
              或包一层 <code>{"guilds": [...]}</code> 的对象。快照里不存在的公会被删除，但已上传的 LOGO 会保留。
            </p>
            <div class="mcg-toolbar__actions">
              <label class="inline-flex items-center gap-2">
                <input type="file" accept="application/json,.json" class="hidden" @change="onPickFile">
                <YdButton :loading="busy === 'upload'">选择文件上传</YdButton>
              </label>
            </div>
          </div>
        </YdCard>

        <YdCard>
          <div class="mcg-section">
            <h3 class="mcg-section-title">接口推送</h3>
            <p class="mcg-hint">把导出 JSON 直接粘贴进来提交，等同于游戏侧把数据推到这个后台。</p>
            <textarea
              v-model="pushJson"
              class="w-full min-h-32 rounded-lg border border-solid p-3 font-mono text-xs"
              placeholder='[{"id":"guild-1","name":"示例公会","level":5,"members":[{"uuid":"...","name":"Steve","rank":"owner"}]}]'
            />
            <div class="mcg-toolbar__actions">
              <YdButton type="primary" :loading="busy === 'push'" @click="push">提交 JSON</YdButton>
            </div>
          </div>
        </YdCard>
      </div>
    </YdLoadingOverlay>
  </YdPageMain>
</template>
