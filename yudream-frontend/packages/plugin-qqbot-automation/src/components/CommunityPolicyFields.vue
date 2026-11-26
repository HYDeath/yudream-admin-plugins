<script setup lang="ts">
import { YdFormItem, YdNumberField, YdSwitch } from '@yudream/components'
import type { CommunitySettings } from '../types'
const props = defineProps<{ modelValue: CommunitySettings, disabled?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: CommunitySettings] }>()
const flags = [{ key: 'reportsEnabled', label: '允许群友引用举报' }, { key: 'searchEnabled', label: '允许群内搜索与“谁 @ 我”' }] as const
const numbers = [
  { key: 'retentionDays', label: '消息保留天数', min: 1, max: 90 },
  { key: 'reportCooldownSeconds', label: '每人举报冷却（秒，0 为关闭）', min: 0, max: 3600 },
  { key: 'warningMuteThreshold', label: '确认警告达到几次后禁言（0 为关闭）', min: 0, max: 100 },
  { key: 'warningMuteSeconds', label: '警告禁言时长（秒）', min: 1, max: 2592000 },
  { key: 'warningKickThreshold', label: '确认警告达到几次后移出群聊（0 为关闭）', min: 0, max: 100 },
] as const
function update(key: keyof CommunitySettings, value: boolean | number) { emit('update:modelValue', { ...props.modelValue, [key]: value }) }
</script>
<template>
  <div class="space-y-4">
    <div class="grid gap-4 sm:grid-cols-2">
      <YdFormItem v-for="flag in flags" :key="flag.key" :label="flag.label">
        <YdSwitch :aria-label="flag.label" :disabled="disabled" :model-value="modelValue[flag.key]" @update:model-value="update(flag.key, $event ?? false)" />
      </YdFormItem>
      <YdFormItem v-for="field in numbers" :key="field.key" :label="field.label">
        <YdNumberField class="w-full" :aria-label="field.label" :disabled="disabled" :min="field.min" :max="field.max" :model-value="Number(modelValue[field.key])" @update:model-value="update(field.key, Math.round($event ?? field.min))" />
      </YdFormItem>
    </div>
    <p class="text-xs text-muted-foreground">搜索只覆盖本群启用后实际收到的消息，最多留存最近 5000 条。举报本身不计警告；确认后按阈值处置，同一成员的同一档处置只执行一次。官方 QQ 的群管理接口还需具备对应权限。</p>
  </div>
</template>
