<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { YdAlert, YdButton, YdSelect } from '@yudream/components'
import { formatGroupLabel, type GroupDiagnostics, type Option } from '../types'

const props = defineProps<{
  connectionId: string
  groups: Option[]
  inspect: (connectionId: string, channelId: string) => Promise<GroupDiagnostics>
}>()
const channelId = ref('')
const result = ref<GroupDiagnostics | null>(null)
const loading = ref(false)
const error = ref('')
let epoch = 0
const options = computed(() => props.groups.map(group => ({ label: formatGroupLabel(group), value: group.id })))
const facts = computed(() => result.value ? [
  ['自动化总开关', result.value.policy.enabled ? '开启' : '关闭'],
  ['入群验证', result.value.policy.joinVerificationEnabled ? '开启' : '关闭'],
  ['风险监测', result.value.policy.riskMonitorEnabled ? '开启' : '关闭'],
  ['自动禁言', result.value.policy.riskMuteEnabled ? '开启' : '关闭'],
  ['禁言指令', result.value.policy.muteCommandEnabled ? '开启' : '关闭'],
  ['机器人群内身份', result.value.botRole],
  ['群消息接收设置', result.value.receiveMessages],
  ['入群申请列表', result.value.protocol === 'official' ? (result.value.joinRequestsReadable ? '可读取' : '不可读取') : '请通过系统日志检查'],
] : [])

watch(() => props.connectionId, () => { channelId.value = '' })
watch(() => [props.connectionId, channelId.value], () => {
  epoch++; result.value = null; error.value = ''; loading.value = false
})
onBeforeUnmount(() => { epoch++ })

async function check() {
  if (!props.connectionId || !channelId.value || loading.value) return
  const request = ++epoch
  loading.value = true; result.value = null; error.value = ''
  try {
    const data = await props.inspect(props.connectionId, channelId.value)
    if (request === epoch) result.value = data
  }
  catch (cause) {
    if (request === epoch) error.value = cause instanceof Error ? cause.message : '群能力检查失败，请稍后重试'
  }
  finally { if (request === epoch) loading.value = false }
}
</script>

<template>
  <div class="space-y-4">
    <p class="text-sm text-muted-foreground">检查已保存的有效策略、机器人群内身份、消息接收范围与入群申请读取权限。检查不会禁言、审批或发送群消息。</p>
    <div class="flex flex-col gap-3 sm:flex-row">
      <YdSelect v-model="channelId" class="w-full" aria-label="待检查的群" placeholder="选择要检查的群" :options="options" :disabled="!connectionId || loading" />
      <YdButton :loading="loading" :disabled="!connectionId || !channelId" @click="check">检查群能力</YdButton>
    </div>
    <YdAlert v-if="error" variant="destructive" title="检查未完成" :description="error" />
    <template v-if="result">
      <dl class="grid grid-cols-1 gap-4 sm:grid-cols-2">
        <div v-for="[label, value] in facts" :key="label" class="space-y-1">
          <dt class="text-xs text-muted-foreground">{{ label }}</dt>
          <dd class="text-sm font-medium">{{ value }}</dd>
        </div>
      </dl>
      <ul v-if="result.issues.length" class="list-disc space-y-2 pl-5 text-sm">
        <li v-for="issue in result.issues" :key="issue">{{ issue }}</li>
      </ul>
    </template>
  </div>
</template>
