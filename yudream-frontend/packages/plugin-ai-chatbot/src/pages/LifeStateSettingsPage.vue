<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AiProviderOption } from '../types'
import type { LifeStateSettings } from '../api/life-state-api'
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { YdAlert, YdButton, YdEmpty, YdForm, YdFormItem, YdLoadingOverlay, YdNumberField, YdPageHeader, YdSelect, YdSettingsLayout, YdSettingsSection, YdSwitch, YdTextarea, useYdToast } from '@yudream/components'
import ModelPolicyFields from '../components/ModelPolicyFields.vue'
import { copyModelPolicy, validateModelPolicy } from '../config/model-policy'
import { useLifeStateScope } from '../composables/use-life-state-scope'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const { api, connectionId, channelId, connectionOptions, groupOptions, ready, error: scopeError, loading: scopeLoading, retry } = useLifeStateScope(props.sdk)
const router = useRouter(), toast = useYdToast()
const active = ref('daily'), loading = ref(false), saving = ref(false), error = ref(''), providerError = ref('')
const providers = ref<AiProviderOption[]>([])
const form = reactive<LifeStateSettings>({ connectionId: '', channelId: '', enabled: false, timezone: 'Asia/Shanghai', historyReferenceDays: 3, extraRequirements: '', models: copyModelPolicy() })
const sections = [{ label: '每日生活背景', value: 'daily' }, { label: '生成模型', value: 'models' }]
const timezoneOptions = computed(() => [...new Set([form.timezone, 'Asia/Shanghai', 'UTC', ...(typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : [])])].map(value => ({ label: value, value })))
let request = 0, disposed = false
const causeText = (cause: unknown) => cause instanceof Error ? cause.message : '操作失败，请稍后重试'
async function loadProviders() {
  providerError.value = ''
  try { const result = await api.providers(); if (!disposed) providers.value = result }
  catch (cause) { if (!disposed) providerError.value = causeText(cause) }
}
async function load() {
  const current = ++request
  error.value = ''; loading.value = false
  if (!ready.value) return
  loading.value = true
  try {
    const result = await api.settings(connectionId.value, channelId.value)
    if (!disposed && current === request) Object.assign(form, result, { models: copyModelPolicy(result.models) })
  }
  catch (cause) { if (!disposed && current === request) error.value = causeText(cause) }
  finally { if (!disposed && current === request) loading.value = false }
}
async function save() {
  if (saving.value || loading.value || !ready.value || error.value || scopeError.value) return
  try { validateModelPolicy(form.models, '生活状态生成：') }
  catch (cause) { toast.error(causeText(cause)); return }
  if (form.extraRequirements.length > 1000) { toast.error('生活背景要求最多 1000 字符'); return }
  saving.value = true
  const current = request
  try {
    const result = await api.saveSettings({ ...form, models: copyModelPolicy(form.models) })
    if (disposed || current !== request) return
    Object.assign(form, result, { models: copyModelPolicy(result.models) }); toast.success('生活状态设置已保存')
  }
  catch (cause) { if (!disposed) toast.error(causeText(cause)) }
  finally { if (!disposed) saving.value = false }
}
function view() { router.push({ path: '/platform/plugins/ai-chatbot/admin/life-state', query: ready.value ? { connectionId: connectionId.value, channelId: channelId.value } : {} }) }
watch([connectionId, channelId], load)
onMounted(loadProviders)
onUnmounted(() => { disposed = true; request++ })
</script>

<template>
  <div class="flex h-full min-h-0 flex-col bg-card">
    <YdPageHeader title="生活状态设置" description="为每个群的机器人角色生成连贯的每日生活背景。">
      <YdButton variant="outline" @click="view">查看日程</YdButton>
      <YdButton :loading="saving" :disabled="!ready || loading || scopeLoading || !!error || !!scopeError" @click="save">保存设置</YdButton>
    </YdPageHeader>
    <div class="mx-auto w-full max-w-[880px] px-4 pt-4">
        <YdForm :model="{ connectionId, channelId }" layout="vertical" class="grid gap-4 sm:grid-cols-2">
          <YdFormItem label="机器人连接"><YdSelect v-model="connectionId" :options="connectionOptions" :disabled="saving" class="w-full" placeholder="选择机器人连接" /></YdFormItem>
          <YdFormItem label="群聊"><YdSelect v-model="channelId" :options="groupOptions" :disabled="!connectionId || saving || scopeLoading" class="w-full" allow-search placeholder="选择群聊" /></YdFormItem>
        </YdForm>
        <YdAlert v-if="scopeError" variant="destructive" title="读取群聊失败"><p class="mb-3 whitespace-pre-wrap break-words">{{ scopeError }}</p><YdButton variant="outline" @click="retry">重试</YdButton></YdAlert>
    </div>
    <YdSettingsLayout v-model="active" :list="sections" surface scroll width-class="max-w-[880px]">
      <template #daily>
        <YdSettingsSection title="每日生活背景" description="沿用群聊配置中的人设；更换人设或时区后，会使用独立的日程。">
          <YdEmpty v-if="!ready" title="先选择机器人和群聊" />
          <YdAlert v-else-if="error" variant="destructive" title="读取设置失败"><p class="mb-3 whitespace-pre-wrap break-words">{{ error }}</p><YdButton variant="outline" @click="load">重试</YdButton></YdAlert>
          <YdLoadingOverlay v-else :loading="loading">
            <YdForm :model="form" layout="vertical">
              <YdFormItem label="启用角色生活状态" extra="启用后每天自动生成一次；当天缺失时，聊天也会触发后台补齐。"><YdSwitch v-model="form.enabled" :disabled="saving" aria-label="启用角色生活状态" /></YdFormItem>
              <YdFormItem label="角色时区" extra="日期、跨日更新和时段匹配都以此时区为准。"><YdSelect v-model="form.timezone" :options="timezoneOptions" :disabled="saving" class="w-full" allow-search /></YdFormItem>
              <YdFormItem label="参考此前成功状态的数量" extra="最多参考最近 7 天，填 0 表示独立生成。"><YdNumberField v-model="form.historyReferenceDays" :min="0" :max="7" :step="1" :disabled="saving" /></YdFormItem>
              <YdFormItem label="固定生活背景要求" extra="例如工作日上课、周末休息、穿搭偏好；最多 1000 字符。"><YdTextarea v-model="form.extraRequirements" :rows="5" :maxlength="1000" :disabled="saving" placeholder="填写符合当前角色的日程偏好" /></YdFormItem>
              <YdAlert title="生成与历史" description="首次状态尚未生成时，机器人继续正常聊天。每天最多自动尝试 3 次，失败会等待后再重试；也可在日程页手动生成。保留今天及最近 7 天的状态，更换人设后只查询新角色的历史。" />
            </YdForm>
          </YdLoadingOverlay>
        </YdSettingsSection>
      </template>
      <template #models>
        <YdSettingsSection title="生成模型" description="生活背景独立生成，可为这项任务选择低成本文本模型。">
          <YdEmpty v-if="!ready" title="先选择机器人和群聊" />
          <YdAlert v-else-if="error" variant="destructive" title="读取设置失败"><p class="mb-3 whitespace-pre-wrap break-words">{{ error }}</p><YdButton variant="outline" @click="load">重试</YdButton></YdAlert>
          <YdLoadingOverlay v-else :loading="loading">
            <YdAlert v-if="providerError" variant="destructive" title="读取模型失败"><p class="mb-3 whitespace-pre-wrap break-words">{{ providerError }}</p><YdButton variant="outline" @click="loadProviders">重试</YdButton></YdAlert>
            <ModelPolicyFields v-model="form.models" :providers="providers" :disabled="saving || loading" />
          </YdLoadingOverlay>
        </YdSettingsSection>
      </template>
    </YdSettingsLayout>
  </div>
</template>
