<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdCheckbox, YdPageHeader, YdPageMain, YdQrcode, YdTag } from '@yudream/components'
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { createBiliApi, errorMessage } from '../api/bili-api'
import type { Qr, TripleCheck, TripleMeta, TripleStatus } from '../types'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createBiliApi(props.sdk)
const meta = ref<TripleMeta | null>(null)
const status = ref<TripleStatus>({ bound: false, verified: false })
const qr = ref<Qr | null>(null)
const result = ref<TripleCheck | null>(null)
const loading = ref(true), busy = ref(false), consent = ref(false)
const error = ref(''), progress = ref(''), waitUntil = ref(0), now = ref(Date.now())
let generation = 0
let pollTimer: ReturnType<typeof setTimeout> | undefined
let tick: ReturnType<typeof setInterval> | undefined
const ready = computed(() => meta.value?.enabled && meta.value.configured)
const account = computed(() => status.value.candidate || (status.value.bound ? { mid: status.value.mid!, name: status.value.name! } : null))
const wait = computed(() => Math.max(0, Math.ceil((waitUntil.value - now.value) / 1000)))
function stop() { generation++; clearTimeout(pollTimer); }
async function load() {
  loading.value = true
  try { [meta.value, status.value] = await Promise.all([api.meta(), api.status()]); error.value = '' }
  catch (e) { error.value = errorMessage(e) }
  finally { loading.value = false }
}
function fail(e: unknown) {
  error.value = errorMessage(e)
  const data = (e as { response?: { data?: { retryAfterSeconds?: number } } }).response?.data
  if (data?.retryAfterSeconds) waitUntil.value = Date.now() + data.retryAfterSeconds * 1000
}
async function start() {
  if (!consent.value || busy.value) return
  stop(); qr.value = null; busy.value = true; result.value = null; error.value = ''
  try {
    qr.value = await api.startQr(); progress.value = '请使用哔哩哔哩 APP 扫码'
    const current = generation
    const poll = async () => {
      if (current !== generation || !qr.value) return
      if (Date.now() >= Number(qr.value.expiresAt)) { progress.value = '二维码已过期，请重新生成'; qr.value = null; return }
      try {
        const response = await api.pollQr(qr.value.ticket)
        if (current !== generation) return
        progress.value = response.message
        if (response.status === 'success') { qr.value = null; status.value = await api.status(); return }
        if (response.status === 'expired') { qr.value = null; return }
        pollTimer = setTimeout(poll, Math.max(2000, qr.value.pollIntervalSeconds * 1000))
      } catch (e) { if (current === generation) { fail(e); qr.value = null } }
    }
    pollTimer = setTimeout(poll, qr.value.pollIntervalSeconds * 1000)
    waitUntil.value = Date.now() + (meta.value?.clickCooldownSeconds ?? 10) * 1000
  } catch (e) { fail(e) }
  finally { busy.value = false }
}
async function action(name: 'check' | 'confirm' | 'reset') {
  if (busy.value) return
  busy.value = true; error.value = ''
  try {
    if (name === 'check') { result.value = await api.check(); progress.value = result.value.message; waitUntil.value = Date.now() + (meta.value?.clickCooldownSeconds ?? 10) * 1000 }
    if (name === 'confirm') { await api.confirm(); progress.value = '已正式绑定，后续换绑请联系管理员' }
    if (name === 'reset') { stop(); await api.reset(); qr.value = null; result.value = null; progress.value = '临时登录已清除，可以重新扫码' }
    status.value = await api.status()
  } catch (e) { fail(e) }
  finally { busy.value = false }
}
onMounted(() => { void load(); tick = setInterval(() => { now.value = Date.now() }, 1000) })
onBeforeUnmount(() => { stop(); clearInterval(tick); qr.value = null; status.value = { bound: false, verified: false } })
</script>

<template>
  <div class="bili-use">
    <YdPageHeader title="B站三连" description="扫码确认账号，读取指定视频的点赞、投币和收藏状态。" />
    <YdPageMain>
      <YdAlert v-if="error" title="操作未完成" :description="error" />
      <p v-if="loading">正在读取核验要求…</p>
      <YdAlert v-else-if="!ready" title="核验尚未开放" description="管理员需要先启用三连并配置宣传视频。" />
      <template v-else>
        <div class="bili-workflow">
          <section class="bili-account" aria-label="B站账号">
            <h2>扫码确认账号</h2>
            <p>扫码只建立临时会话。你可以先完成三连核验，再决定是否正式绑定。</p>
            <YdCheckbox v-model="consent">同意临时读取我的 B站账号和三连状态，不代替我点赞或投币</YdCheckbox>
            <div v-if="account" class="bili-account-name">
              <strong>{{ account.name || 'B站用户' }}</strong>
              <span>UID {{ account.mid }}</span>
              <YdTag :variant="status.bound ? 'default' : 'outline'">{{ status.bound ? '已正式绑定' : '临时登录' }}</YdTag>
            </div>
            <YdQrcode v-if="qr" :value="qr.url" :size="210" label="B站登录二维码" />
            <p v-if="progress" role="status">{{ progress }}</p>
            <div class="bili-actions">
              <YdButton :disabled="!consent || busy || wait > 0" :loading="busy" variant="outline" @click="start">{{ qr ? '重新生成二维码' : status.bound ? '重新扫码授权' : '生成登录二维码' }}</YdButton>
              <YdButton v-if="account" :disabled="busy || wait > 0" @click="action('check')">{{ wait ? `${wait} 秒后可检测` : '检测三连' }}</YdButton>
            </div>
            <div v-if="status.candidate" class="bili-actions">
              <YdButton :disabled="busy" variant="outline" @click="action('confirm')">{{ status.bound ? '更新绑定会话' : '确认正式绑定此账号' }}</YdButton>
              <YdButton :disabled="busy" variant="ghost" @click="action('reset')">清除临时登录</YdButton>
            </div>
            <p v-if="status.bound">正式绑定后不支持自行更换账号；需要解绑时请联系管理员。</p>
          </section>
          <section class="bili-videos" aria-label="指定视频">
            <h2>完成任意一个视频</h2>
            <p>点赞、投币至少 {{ meta?.coinsRequired }} 个并收藏；核验结果有效 {{ meta?.proofMinutes }} 分钟。</p>
            <ol class="bili-video-list">
              <li v-for="bvid in meta?.bvids" :key="bvid">
                <a :href="`https://www.bilibili.com/video/${bvid}`" target="_blank" rel="noopener noreferrer">{{ bvid }}</a>
                <template v-if="result?.videos.some(v => v.bvid === bvid)">
                  <div v-for="item in result.videos.filter(v => v.bvid === bvid)" :key="item.bvid" class="bili-result">
                    <span>点赞 {{ item.liked ? '已完成' : '未完成' }}</span><span>投币 {{ item.coins }}</span><span>收藏 {{ item.favoured ? '已完成' : '未完成' }}</span>
                    <YdTag :variant="item.completed ? 'default' : 'outline'">{{ item.completed ? '核验通过' : '尚未完成' }}</YdTag>
                  </div>
                </template>
                <p v-else>{{ result?.completed ? '已由其他视频通过，无需继续检测' : '尚未检测' }}</p>
              </li>
            </ol>
            <YdAlert v-if="result?.completed || status.verified" title="三连核验通过" description="现在可以返回注册审核提交申请。正式绑定与审核申请是独立操作。" />
            <a href="/platform/plugins/registration-review">返回注册审核</a>
          </section>
        </div>
      </template>
    </YdPageMain>
  </div>
</template>
