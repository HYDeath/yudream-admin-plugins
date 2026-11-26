<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { FaAlert, FaButton, FaInput, FaLabel, FaTag } from '@yudream/components'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { createGeetestApi } from '../api/geetest-api'
import { errorMessage, toNumber } from '../types'

/**
 * 注册页人机验证面板。
 *
 * 宿主在弹层里渲染本组件（props: sdk / email），验证通过后关闭弹层，
 * 用户继续提交注册——票据已按 username+email 落在服务端，注册拦截器会核销。
 */
const props = defineProps<{ sdk: YuDreamPluginSdk, email?: string }>()

const api = createGeetestApi(props.sdk)

const loading = ref(true)
const submitting = ref(false)
const verifiying = ref(false)
const verified = ref(false)
const error = ref('')
const notice = ref('')
const mode = ref<'online' | 'offline' | 'disabled'>('disabled')
const captchaId = ref('')
const username = ref('')
const nonce = ref('')
const challengeId = ref('')
const challengePrefix = ref('')
const difficulty = ref(4)
const solution = ref('')
const uuid = ref('')

const geetestHost = ref<HTMLDivElement | null>(null)
let captcha: GeeTestCaptchaInstance | null = null
let abort = false

const modeLabel = computed(() => {
  if (mode.value === 'online')
    return '极验验证'
  if (mode.value === 'offline')
    return '本地验证'
  return '未启用'
})

onMounted(async () => {
  if (typeof window !== 'undefined') {
    uuid.value = localStorage.getItem('yudream-device-uuid') || ''
  }
  try {
    const config = await api.config()
    mode.value = config.mode
    captchaId.value = config.captchaId
    if (config.banned) {
      error.value = '当前网络验证失败次数过多，请稍后再试'
      return
    }
    if (!config.required) {
      notice.value = '本站未启用注册人机验证'
      verified.value = true
      return
    }
    if (config.mode === 'online')
      await mountGeetest()
    else
      await loadOfflineChallenge()
  }
  catch (e) {
    error.value = errorMessage(e)
  }
  finally {
    loading.value = false
  }
})

onBeforeUnmount(() => {
  abort = true
  captcha?.destroy?.()
  captcha = null
})

/** 动态加载极验 4.0 前端脚本（仅在线模式）。 */
async function loadGeetestScript() {
  if (window.initGeetest4)
    return
  await new Promise<void>((resolve, reject) => {
    const existing = document.querySelector<HTMLScriptElement>('script[data-gt4]')
    if (existing) {
      existing.addEventListener('load', () => resolve(), { once: true })
      existing.addEventListener('error', () => reject(new Error('极验脚本加载失败')), { once: true })
      return
    }
    const script = document.createElement('script')
    script.src = 'https://static.geetest.com/v4/gt4.js'
    script.async = true
    script.dataset.gt4 = '1'
    script.onload = () => resolve()
    script.onerror = () => reject(new Error('极验脚本加载失败，请稍后再试'))
    document.head.appendChild(script)
  })
}

async function mountGeetest() {
  await loadGeetestScript()
  if (!window.initGeetest4)
    throw new Error('极验脚本未就绪')
  window.initGeetest4({ captchaId: captchaId.value }, (instance) => {
    captcha = instance
    if (geetestHost.value)
      instance.appendTo(geetestHost.value)
    instance.onSuccess?.(() => {
      void submitOnline()
    })
    instance.onError?.(() => {
      error.value = '极验加载异常，已切换本地验证'
      mode.value = 'offline'
      void loadOfflineChallenge()
    })
  })
}

async function submitOnline() {
  const result = captcha?.getValidate()
  if (!result) {
    error.value = '请先完成人机验证'
    return
  }
  await postVerify({
    username: username.value,
    email: props.email || '',
    uuid: uuid.value || undefined,
    lot_number: result.lot_number,
    captcha_output: result.captcha_output,
    pass_token: result.pass_token,
    gen_time: result.gen_time,
  })
}

/** 离线兜底：取一次性挑战，本地算出满足难度的 nonce。 */
async function loadOfflineChallenge() {
  if (!username.value) {
    // 用户名还没填时先拿挑战也无意义（挑战与主体绑定），等提交时再取
    return
  }
  const challenge = await api.challenge({
    username: username.value,
    email: props.email || '',
    uuid: uuid.value || undefined,
  })
  if (challenge.whitelisted) {
    verifiying.value = true
    await postVerify({ username: username.value, email: props.email || '', uuid: uuid.value || undefined })
    return
  }
  challengeId.value = challenge.challengeId || ''
  challengePrefix.value = challenge.prefix || ''
  difficulty.value = toNumber(challenge.difficulty, 4)
  nonce.value = ''
  solution.value = ''
}

async function submitOffline() {
  submitting.value = true
  error.value = ''
  try {
    if (!challengeId.value)
      await loadOfflineChallenge()
    if (!challengeId.value) {
      error.value = '请先填写用户名与邮箱'
      return
    }
    const found = await solveChallenge(challengePrefix.value, difficulty.value)
    if (!found) {
      error.value = '本地验证未完成，请重试'
      return
    }
    await postVerify({
      username: username.value,
      email: props.email || '',
      uuid: uuid.value || undefined,
      challengeId: challengeId.value,
      nonce: found,
    })
  }
  catch (e) {
    error.value = errorMessage(e)
  }
  finally {
    submitting.value = false
  }
}

async function postVerify(payload: Parameters<typeof api.verify>[0]) {
  verifiying.value = true
  error.value = ''
  try {
    await api.verify(payload)
    verified.value = true
    notice.value = '人机验证已完成，可以继续注册'
  }
  catch (e) {
    error.value = errorMessage(e)
    challengeId.value = ''
    if (mode.value === 'offline')
      await loadOfflineChallenge()
    captcha?.reset?.()
  }
  finally {
    verifiying.value = false
  }
}

/**
 * 浏览器端 proof-of-work：寻找 nonce 使 sha256(prefix:nonce) 有 difficulty 个前导 0。
 * 分片让出主线程，避免页面假死。
 */
async function solveChallenge(prefix: string, level: number): Promise<string | false> {
  if (!prefix)
    return false
  const encoder = new TextEncoder()
  const need = Math.max(1, level)
  const batch = 500
  for (let start = 0; start < 3_000_000; start += batch) {
    if (abort)
      return false
    for (let i = start; i < start + batch; i++) {
      const candidate = String(i)
      const digest = await sha256Hex(encoder.encode(`${prefix}:${candidate}`))
      if (digest.slice(0, need) === '0'.repeat(need)) {
        solution.value = candidate
        return candidate
      }
    }
    await new Promise(resolve => setTimeout(resolve, 0))
    // 进度提示
    nonce.value = `${Math.min(100, Math.round(start / 30_000))}%`
  }
  return false
}

async function sha256Hex(bytes: Uint8Array): Promise<string> {
  const buffer = await crypto.subtle.digest('SHA-256', bytes as unknown as BufferSource)
  return Array.from(new Uint8Array(buffer))
    .map(byte => byte.toString(16).padStart(2, '0'))
    .join('')
}
</script>

<template>
  <div class="gtc-panel">
    <div class="gtc-head">
      <span class="gtc-title">人机验证</span>
      <FaTag size="sm" :variant="verified ? 'outline' : 'secondary'">{{ modeLabel }}</FaTag>
    </div>

    <FaAlert v-if="error" variant="destructive">
      {{ error }}
    </FaAlert>
    <FaAlert v-else-if="notice">
      {{ notice }}
    </FaAlert>

    <div v-if="loading" class="gtc-muted">
      正在准备验证…
    </div>

    <template v-else-if="!verified">
      <div v-if="mode === 'online'" ref="geetestHost" class="gtc-host" />

      <template v-else>
        <div class="gtc-field">
          <FaLabel>用户名</FaLabel>
          <FaInput v-model="username" type="text" placeholder="与注册时填写的用户名一致" />
        </div>
        <div class="gtc-field">
          <FaLabel>邮箱</FaLabel>
          <FaInput :model-value="props.email || ''" type="email" disabled />
        </div>
        <FaButton variant="default" :loading="submitting || verifiying" @click="submitOffline">
          开始本地验证
        </FaButton>
        <div v-if="nonce" class="gtc-muted">
          正在计算挑战 {{ nonce }}
        </div>
      </template>

      <div v-if="mode === 'online'" class="gtc-field">
        <FaLabel>用户名</FaLabel>
        <FaInput v-model="username" type="text" placeholder="与注册时填写的用户名一致" />
      </div>

      <p class="gtc-muted">
        验证结果绑定到用户名与邮箱，完成一次仅可用于本次注册。
      </p>
    </template>

    <FaAlert v-else variant="default">
      验证已完成，返回注册表单继续提交即可。
    </FaAlert>
  </div>
</template>

<style scoped>
.gtc-panel {
  display: grid;
  gap: 14px;
}
.gtc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.gtc-title {
  font-size: 15px;
  font-weight: 600;
}
.gtc-field {
  display: grid;
  gap: 6px;
}
.gtc-host {
  min-height: 44px;
}
.gtc-muted {
  margin: 0;
  color: var(--color-text-3, #86909c);
  font-size: 12px;
  line-height: 1.6;
}
</style>
