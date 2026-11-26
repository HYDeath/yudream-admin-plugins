<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { YdAlert, YdBadge, YdButton, YdLoadingOverlay, YdModal } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { createQqbotAutomationApi } from '../api/qqbot-automation-api'
import type { MediaPlatform, MediaPlatformSession } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const open = defineModel<boolean>({ default: false })
const api = createQqbotAutomationApi(props.sdk)
const platforms: { code: MediaPlatform, name: string }[] = [{ code: 'bilibili', name: 'B 站' }, { code: 'douyin', name: '抖音' }]
const sessions = ref<Partial<Record<MediaPlatform, MediaPlatformSession>>>({})
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const active = ref<MediaPlatform | null>(null)
let timer: ReturnType<typeof setTimeout> | undefined
let generation = 0
const current = computed(() => active.value ? sessions.value[active.value] : undefined)
const statusNames: Record<MediaPlatformSession['status'], string> = {
  UNCONFIGURED: '尚未配置', EMPTY: '未登录', EXPIRED: '需重新登录', PENDING: '等待扫码', SAVED: '已保存登录态',
}
function message(cause: unknown) {
  const data = (cause as { response?: { data?: { message?: string } } })?.response?.data
  return data?.message || (cause instanceof Error ? cause.message : '') || '平台登录操作失败'
}
function stopPolling() { if (timer) clearTimeout(timer); timer = undefined }
function schedule() {
  stopPolling()
  if (open.value && active.value && current.value?.status === 'PENDING') {
    timer = setTimeout(() => { if (active.value) void operate(active.value, 'status') }, 5000)
  }
}
async function operate(platform: MediaPlatform, operation: 'status' | 'start' | 'clear' | 'cancel') {
  if (busy.value) return
  const run = generation
  busy.value = true
  error.value = ''
  stopPolling()
  if (operation === 'start') active.value = platform
  try {
    const result = await api.platformSession(platform, operation)
    if (!open.value || run !== generation) return
    sessions.value[platform] = result
    if (result.status !== 'PENDING' && active.value === platform) active.value = null
    schedule()
  }
  catch (cause) {
    if (open.value && run === generation) {
      error.value = message(cause)
      if (operation === 'start') {
        active.value = null
        void api.platformSession(platform, 'cancel').catch(() => undefined)
      }
    }
  }
  finally { if (run === generation) busy.value = false }
}
async function load() {
  const run = ++generation
  loading.value = true
  busy.value = false
  error.value = ''
  const results = await Promise.allSettled(platforms.map(async item => {
    const session = await api.platformSession(item.code)
    if (run === generation && open.value) sessions.value[item.code] = session
  }))
  if (run !== generation || !open.value) return
  const failed = results.find(item => item.status === 'rejected')
  if (failed?.status === 'rejected') error.value = message(failed.reason)
  active.value = platforms.find(item => sessions.value[item.code]?.status === 'PENDING')?.code ?? null
  schedule()
  loading.value = false
}
function cancelPending() {
  stopPolling()
  generation++
  const platform = active.value
  active.value = null
  busy.value = false
  if (platform) void api.platformSession(platform, 'cancel').catch(() => undefined)
}
watch(open, value => { if (value) void load(); else cancelPending() })
onBeforeUnmount(cancelPending)
</script>

<template>
  <YdModal v-model="open" title="平台登录态" description="扫码授权后，视频解析会自动复用平台会话。通用网页搜索使用匿名会话。" :show-confirm-button="false" show-cancel-button cancel-button-text="关闭" class="max-w-[94vw] sm:max-w-4xl">
    <YdAlert v-if="error" variant="destructive" title="操作未完成" :description="error" />
    <YdButton v-if="error" variant="outline" :disabled="busy || loading" @click="load">重新检查</YdButton>
    <YdLoadingOverlay :loading="loading">
      <div class="platform-session-list">
        <section v-for="item in platforms" :key="item.code" class="platform-session-row">
          <div>
            <h3 class="font-medium">{{ item.name }} <YdBadge variant="secondary" :value="sessions[item.code] ? statusNames[sessions[item.code]!.status] : error && !loading ? '未能读取' : '正在检查'" /></h3>
            <p class="text-sm text-muted-foreground">{{ sessions[item.code]?.message || (error && !loading ? '请重新检查平台状态' : '请稍候') }}</p>
          </div>
          <div class="flex flex-wrap gap-2">
            <YdButton variant="outline" :disabled="busy || !!active || !sessions[item.code] || sessions[item.code]?.status === 'UNCONFIGURED'" @click="operate(item.code, 'start')">扫码登录</YdButton>
            <YdButton v-if="sessions[item.code]?.status === 'SAVED' || sessions[item.code]?.status === 'EXPIRED'" variant="ghost" :disabled="busy || !!active" @click="operate(item.code, 'clear')">退出登录</YdButton>
          </div>
        </section>
        <section v-if="active && current" class="platform-login-preview">
          <p class="text-sm">请用{{ active === 'bilibili' ? '哔哩哔哩' : '抖音' }} App 扫码并确认，页面每 5 秒检查一次，5 分钟后关闭。</p>
          <img v-if="current.screenshotUrl" :src="current.screenshotUrl" alt="平台扫码登录页面" class="platform-login-image">
          <div class="flex flex-wrap gap-2">
            <YdButton variant="outline" :disabled="busy" @click="operate(active, 'status')">检查登录结果</YdButton>
            <YdButton variant="ghost" :disabled="busy" @click="operate(active, 'cancel')">取消本次登录</YdButton>
          </div>
        </section>
      </div>
    </YdLoadingOverlay>
    <p class="mt-3 text-sm text-muted-foreground">登录态加密保存在系统渲染服务中。平台要求重新授权或出现验证码时，请重新扫码；登录不保证消除平台风控。</p>
  </YdModal>
</template>

<style scoped>
.platform-session-list { display: grid; gap: 16px; }
.platform-session-row { display: flex; justify-content: space-between; align-items: center; gap: 16px; padding-block: 12px; border-bottom: 1px solid var(--color-border-2); }
.platform-login-preview { display: grid; gap: 12px; }
.platform-login-image { display: block; width: 100%; height: auto; max-height: 60vh; object-fit: contain; background: var(--color-bg-1); }
@media (max-width: 640px) { .platform-session-row { align-items: flex-start; flex-direction: column; } }
</style>
