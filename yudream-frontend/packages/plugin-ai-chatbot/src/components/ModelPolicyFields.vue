<script setup lang="ts">
import type { AiProviderOption, ModelPolicy, ModelSelection } from '../types'
import { computed } from 'vue'
import { YdButton, YdSelect } from '@yudream/components'

const props = withDefaults(defineProps<{
  modelValue: ModelPolicy
  providers: AiProviderOption[]
  disabled?: boolean
  defaultLabel?: string
}>(), { disabled: false, defaultLabel: '宿主默认模型' })
const emit = defineEmits<{ 'update:modelValue': [value: ModelPolicy] }>()
const key = (model: ModelSelection) => model.providerCode ? JSON.stringify([model.providerCode, model.modelCode]) : ''
const available = computed(() => props.providers.flatMap(provider => (provider.models ?? []).map(model => ({
  label: `${provider.name || provider.code} / ${model.name || model.code}`,
  value: JSON.stringify([provider.code, model.code]),
}))))
function options(model: ModelSelection, primary = false) {
  const result = [...available.value]
  const selected = key(model)
  if (selected && !result.some(option => option.value === selected)) result.unshift({ label: `当前不可用：${model.providerCode} / ${model.modelCode || '默认'}`, value: selected })
  if (primary) result.unshift({ label: props.defaultLabel, value: '' })
  return result
}
function selection(value: unknown): ModelSelection {
  if (typeof value !== 'string' || !value) return { providerCode: '', modelCode: '' }
  const [providerCode, modelCode] = JSON.parse(value) as [string, string]
  return { providerCode, modelCode }
}
function primary(value: unknown) { emit('update:modelValue', { ...props.modelValue, ...selection(value) }) }
function update(index: number, value: unknown) {
  emit('update:modelValue', { ...props.modelValue, fallbackModels: props.modelValue.fallbackModels.map((model, position) => position === index ? selection(value) : model) })
}
function add() {
  if (props.modelValue.fallbackModels.length < 10) emit('update:modelValue', { ...props.modelValue, fallbackModels: [...props.modelValue.fallbackModels, { providerCode: '', modelCode: '' }] })
}
function remove(index: number) { emit('update:modelValue', { ...props.modelValue, fallbackModels: props.modelValue.fallbackModels.filter((_, position) => position !== index) }) }
function move(index: number, offset: number) {
  const models = [...props.modelValue.fallbackModels], target = index + offset
  if (target < 0 || target >= models.length) return
  ;[models[index], models[target]] = [models[target], models[index]]
  emit('update:modelValue', { ...props.modelValue, fallbackModels: models })
}
</script>

<template>
  <div class="grid min-w-0 gap-3">
    <label class="grid min-w-0 gap-2">
      <span class="text-sm">首选模型</span>
      <YdSelect :model-value="key(modelValue)" :options="options(modelValue, true)" :disabled="disabled" placeholder="选择首选模型" class="w-full" @update:model-value="primary" />
    </label>
    <div class="flex flex-wrap items-center justify-between gap-2">
      <span class="text-sm">备用模型（按顺序尝试，最多 10 个）</span>
      <YdButton type="button" size="sm" variant="outline" :disabled="disabled || modelValue.fallbackModels.length >= 10 || !available.length" @click="add">添加备用模型</YdButton>
    </div>
    <div v-for="(model, index) in modelValue.fallbackModels" :key="index" class="grid min-w-0 gap-2 rounded border p-3 sm:grid-cols-[minmax(0,1fr)_auto]">
      <label class="grid min-w-0 gap-2">
        <span class="text-sm">备用 {{ index + 1 }}</span>
        <YdSelect :model-value="key(model)" :options="options(model)" :disabled="disabled" placeholder="选择备用模型" class="w-full" @update:model-value="update(index, $event)" />
      </label>
      <div class="flex flex-wrap items-end gap-2">
        <YdButton type="button" size="sm" variant="outline" :disabled="disabled || index === 0" :aria-label="`上移备用模型 ${index + 1}`" @click="move(index, -1)">上移</YdButton>
        <YdButton type="button" size="sm" variant="outline" :disabled="disabled || index === modelValue.fallbackModels.length - 1" :aria-label="`下移备用模型 ${index + 1}`" @click="move(index, 1)">下移</YdButton>
        <YdButton type="button" size="sm" variant="outline" :disabled="disabled" :aria-label="`移除备用模型 ${index + 1}`" @click="remove(index)">移除</YdButton>
      </div>
    </div>
    <p class="text-xs text-muted-foreground">失败后自动切换到下一个指定模型。失败模型冷却 5 分钟；到期后由下一次任务按原顺序重新尝试。列表全部不可用时等待重试，不调用列表外的模型。</p>
    <p v-if="!available.length" class="text-xs text-muted-foreground">暂无可选模型，请先在系统 AI 能力中配置供应商和模型。</p>
  </div>
</template>
