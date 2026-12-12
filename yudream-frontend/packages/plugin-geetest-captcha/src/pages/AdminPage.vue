<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import {
  YdAlert,
  YdButton,
  YdInput,
  YdInputTag,
  YdLabel,
  YdNumberField,
  YdPageHeader,
  YdSettingsSection,
  YdSwitch,
  YdTag,
  useYdToast,
} from '@yudream/components'
import { onMounted, reactive, ref } from 'vue'
import { createGeetestApi } from '../api/geetest-api'
import type { AuditRecord, GeetestSettings } from '../types'
import { errorMessage, toNumber } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createGeetestApi(props.sdk)
const toast = useYdToast()

const loading = ref(true)
const saving = ref(false)
const error = ref('')
const captchaKey = ref('')
const records = ref<AuditRecord[]>([])
const total = ref(0)

const form = reactive<GeetestSettings>({
  enabled: false,
  captchaId: '',
  captchaKeyConfigured: false,
  offlineEnabled: false,
  riskControlEnabled: true,
  maxFailures: 5,
  banMinutes: 30,
  whitelistIps: [],
  whitelistUuids: [],
  validateTimeoutMs: 3000,
  validateRetry: 1,
  validateEndpoint: 'https://gcaptcha4.geetest.com/validate',
  ticketTtlSeconds: 300,
  failureWindowMinutes: 30,
})

onMounted(async () => {
  try {
    const [settings, audit] = await Promise.all([
      api.settings(),
      api.audit(1, 20).catch(() => ({ records: [], total: 0, page: 1, size: 20 })),
    ])
    applySettings(settings)
    records.value = audit.records || []
    total.value = toNumber(audit.total)
  }
  catch (e) {
    error.value = errorMessage(e)
  }
  finally {
    loading.value = false
  }
})

function applySettings(settings: GeetestSettings) {
  form.enabled = !!settings.enabled
  form.captchaId = settings.captchaId || ''
  form.captchaKeyConfigured = !!settings.captchaKeyConfigured
  form.offlineEnabled = !!settings.offlineEnabled
  form.riskControlEnabled = !!settings.riskControlEnabled
  form.maxFailures = toNumber(settings.maxFailures, 5)
  form.banMinutes = toNumber(settings.banMinutes, 30)
  form.whitelistIps = [...(settings.whitelistIps || [])]
  form.whitelistUuids = [...(settings.whitelistUuids || [])]
  form.validateTimeoutMs = toNumber(settings.validateTimeoutMs, 3000)
  form.validateRetry = toNumber(settings.validateRetry, 1)
  form.validateEndpoint = settings.validateEndpoint || ''
  form.ticketTtlSeconds = toNumber(settings.ticketTtlSeconds, 300)
  form.failureWindowMinutes = toNumber(settings.failureWindowMinutes, 30)
}

async function save() {
  saving.value = true
  error.value = ''
  try {
    const payload = { ...form } as GeetestSettings & { captchaKey?: string }
    if (captchaKey.value.trim())
      payload.captchaKey = captchaKey.value.trim()
    const saved = await api.saveSettings(payload)
    applySettings(saved)
    captchaKey.value = ''
    toast.success({ content: '配置已保存' })
  }
  catch (e) {
    error.value = errorMessage(e)
  }
  finally {
    saving.value = false
  }
}

async function refreshAudit() {
  try {
    const audit = await api.audit(1, 20)
    records.value = audit.records || []
    total.value = toNumber(audit.total)
  }
  catch (e) {
    error.value = errorMessage(e)
  }
}

function formatTime(value: unknown): string {
  const millis = toNumber(value)
  if (!millis)
    return '-'
  return new Date(millis).toLocaleString()
}

function outcomeLabel(value?: string): string {
  if (value === 'success')
    return '通过'
  if (value === 'degraded')
    return '降级放行'
  return '失败'
}
</script>

<template>
  <div class="gtc-admin">
    <YdPageHeader title="人机验证" description="注册流程接入极验 4.0：服务端二次校验、离线降级与失败风控。">
      <YdButton variant="default" :loading="saving" @click="save">
        保存配置
      </YdButton>
    </YdPageHeader>

    <YdAlert v-if="error" variant="destructive">
      {{ error }}
    </YdAlert>
    <YdAlert v-else-if="loading" variant="default">
      正在加载配置…
    </YdAlert>

    <YdSettingsSection title="极验接入" description="captchaId 为公开参数；captchaKey 只写入服务端加密存储，保存后不再回显。">
      <div class="gtc-grid">
        <div class="gtc-switch-row">
          <YdSwitch v-model="form.enabled" />
          <div class="gtc-switch-copy">
            <strong>启用注册人机验证</strong>
            <small>关闭后注册不再要求完成验证。</small>
          </div>
        </div>
        <div class="gtc-switch-row">
          <YdSwitch v-model="form.offlineEnabled" />
          <div class="gtc-switch-copy">
            <strong>离线降级</strong>
            <small>极验不可达时用本地挑战兜底；也可在此强制全程离线。</small>
          </div>
        </div>
        <div class="gtc-field">
          <YdLabel>captchaId</YdLabel>
          <YdInput v-model="form.captchaId" type="text" placeholder="极验后台的验证 ID" />
        </div>
        <div class="gtc-field">
          <YdLabel>captchaKey</YdLabel>
          <YdInput
            v-model="captchaKey"
            type="password"
            :placeholder="form.captchaKeyConfigured ? '已配置，留空则不修改' : '尚未配置，请填写私钥'"
          />
          <small class="gtc-hint">
            <YdTag v-if="form.captchaKeyConfigured" size="sm" variant="outline">已配置</YdTag>
            <YdTag v-else size="sm" variant="secondary">未配置</YdTag>
            也可通过环境变量 YUDREAM_GEETEST_CAPTCHA_KEY 注入。
          </small>
        </div>
        <div class="gtc-field">
          <YdLabel>二次校验地址</YdLabel>
          <YdInput v-model="form.validateEndpoint" type="text" />
        </div>
        <div class="gtc-field">
          <YdLabel>校验超时（毫秒）</YdLabel>
          <YdNumberField v-model="form.validateTimeoutMs" :min="200" :max="15000" :step="100" />
        </div>
        <div class="gtc-field">
          <YdLabel>超时重试次数</YdLabel>
          <YdNumberField v-model="form.validateRetry" :min="0" :max="3" />
        </div>
        <div class="gtc-field">
          <YdLabel>票据有效期（秒）</YdLabel>
          <YdNumberField v-model="form.ticketTtlSeconds" :min="30" :max="3600" :step="30" />
        </div>
      </div>
    </YdSettingsSection>

    <YdSettingsSection title="失败风控" description="按来源 IP 统计失败次数，超阈值临时封禁。">
      <div class="gtc-grid">
        <div class="gtc-switch-row">
          <YdSwitch v-model="form.riskControlEnabled" />
          <div class="gtc-switch-copy">
            <strong>启用风控</strong>
            <small>命中阈值后该 IP 在封禁时长内无法完成验证。</small>
          </div>
        </div>
        <div class="gtc-field">
          <YdLabel>允许失败次数</YdLabel>
          <YdNumberField v-model="form.maxFailures" :min="1" :max="1000" />
        </div>
        <div class="gtc-field">
          <YdLabel>封禁时长（分钟）</YdLabel>
          <YdNumberField v-model="form.banMinutes" :min="1" :max="43200" />
        </div>
        <div class="gtc-field">
          <YdLabel>统计窗口（分钟）</YdLabel>
          <YdNumberField v-model="form.failureWindowMinutes" :min="1" :max="1440" />
        </div>
      </div>
    </YdSettingsSection>

    <YdSettingsSection title="白名单" description="命中的 IP 或设备标识跳过人机验证。">
      <div class="gtc-grid">
        <div class="gtc-field">
          <YdLabel>IP 白名单</YdLabel>
          <YdInputTag v-model="form.whitelistIps" placeholder="输入后回车添加" />
        </div>
        <div class="gtc-field">
          <YdLabel>UUID 白名单</YdLabel>
          <YdInputTag v-model="form.whitelistUuids" placeholder="输入后回车添加" />
        </div>
      </div>
    </YdSettingsSection>

    <YdSettingsSection title="失败审计" description="只记录来源 IP、时间、原因与票据摘要，不含密钥与完整票据。">
      <template #footer>
        <YdButton variant="outline" size="sm" @click="refreshAudit">
          刷新
        </YdButton>
      </template>
      <div class="gtc-audit">
        <div class="gtc-audit-head">
          <span>共 {{ total }} 条</span>
        </div>
        <div v-if="!records.length" class="gtc-hint">
          暂无记录
        </div>
        <div v-for="(record, index) in records" :key="record.id || index" class="gtc-audit-row">
          <YdTag size="sm" :variant="record.outcome === 'success' ? 'outline' : 'secondary'">
            {{ outcomeLabel(record.outcome) }}
          </YdTag>
          <span class="gtc-audit-ip">{{ record.clientIp || '-' }}</span>
          <span class="gtc-audit-mode">{{ record.mode || '-' }}</span>
          <span class="gtc-audit-reason">{{ record.reason || '-' }}</span>
          <span class="gtc-audit-time">{{ formatTime(record.atMillis) }}</span>
        </div>
      </div>
    </YdSettingsSection>
  </div>
</template>

<style scoped>
.gtc-admin {
  display: grid;
  gap: 16px;
  min-width: 0;
}
.gtc-grid {
  display: grid;
  gap: 14px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.gtc-field {
  display: grid;
  gap: 7px;
  min-width: 0;
}
.gtc-switch-row {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}
.gtc-switch-copy {
  display: grid;
  gap: 4px;
  min-width: 0;
}
.gtc-switch-copy strong {
  font-size: 14px;
}
.gtc-switch-copy small,
.gtc-hint {
  color: var(--color-text-3, #86909c);
  font-size: 12px;
  line-height: 1.5;
}
.gtc-audit {
  display: grid;
  gap: 8px;
}
.gtc-audit-head {
  color: var(--color-text-3, #86909c);
  font-size: 12px;
}
.gtc-audit-row {
  display: grid;
  grid-template-columns: 92px 140px 90px minmax(0, 1fr) 170px;
  gap: 10px;
  align-items: center;
  padding: 8px 0;
  border-bottom: 1px solid var(--color-border-2, #e5e6eb);
  font-size: 13px;
}
.gtc-audit-ip,
.gtc-audit-mode,
.gtc-audit-reason {
  overflow-wrap: anywhere;
}
.gtc-audit-time {
  color: var(--color-text-3, #86909c);
  font-size: 12px;
}
@media (max-width: 900px) {
  .gtc-grid {
    grid-template-columns: 1fr;
  }
  .gtc-audit-row {
    grid-template-columns: 1fr;
    gap: 4px;
  }
}
</style>
