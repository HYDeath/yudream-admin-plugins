<script setup lang="ts">
import type { PollsApi } from '../api/polls-api'
import type { SettingField, SettingValues } from '../types'
import { YdButton, YdInput, YdPageHeader, YdSwitch, YdTag, useYdToast } from '@yudream/components'
import { computed, onMounted, ref } from 'vue'

const props = defineProps<{ model: { api: PollsApi } }>()
const api = props.model.api
const toast = useYdToast()

type Section = { code: string, title: string, description?: string, fields: SettingField[] }

const loading = ref(false)
const saving = ref(false)
const sections = ref<Section[]>([])
const values = ref<SettingValues>({})
const original = ref<SettingValues>({})
const failed = ref(false)

const dirty = computed(() => JSON.stringify(values.value) !== JSON.stringify(original.value))

function listText(field: SettingField) {
  const value = values.value[field.key]
  return Array.isArray(value) ? value.join(', ') : String(value ?? '')
}

function setList(field: SettingField, text: string) {
  values.value = {
    ...values.value,
    [field.key]: text.split(/[,，\s]+/).map(item => item.trim()).filter(Boolean),
  }
}

function setNumber(field: SettingField, text: string) {
  const parsed = Number.parseInt(text, 10)
  values.value = {
    ...values.value,
    [field.key]: Number.isNaN(parsed) ? 0 : parsed,
  }
}

async function load() {
  loading.value = true
  failed.value = false
  try {
    const [schema, current] = await Promise.all([api.settingSchema(), api.settings()])
    sections.value = schema?.sections ?? []
    // 用 schema 的默认值补齐缺失字段，保证表单完整
    const merged: SettingValues = {}
    for (const section of sections.value) {
      for (const field of section.fields) {
        merged[field.key] = current[field.key] ?? field.default ?? (field.type === 'switch' ? false : field.type === 'number' ? 0 : field.type === 'tags' ? [] : '')
      }
    }
    values.value = merged
    original.value = JSON.parse(JSON.stringify(merged))
  }
  catch (error) {
    failed.value = true
    toast.error('设置 schema 加载失败，请确认插件版本与宿主匹配')
  }
  finally {
    loading.value = false
  }
}

async function save() {
  saving.value = true
  try {
    const saved = await api.saveSettings(values.value)
    values.value = { ...saved }
    original.value = JSON.parse(JSON.stringify(saved))
    toast.success('设置已保存')
  }
  catch (error) {
    const body = (error as { response?: { data?: { message?: string } } })?.response?.data
    toast.error(body?.message ?? String((error as Error)?.message ?? '保存失败'))
  }
  finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="p-4 flex flex-col gap-4">
    <YdPageHeader title="投票设置" description="功能开关、参与参数与风控统一在此配置；字段由插件声明，保存后立即生效。">
      <YdButton :disabled="!dirty" :loading="saving" @click="save">保存设置</YdButton>
    </YdPageHeader>

    <div v-if="loading" class="polls-card polls-empty">加载中…</div>
    <div v-else-if="failed" class="polls-card polls-empty">
      无法读取设置 schema。插件 jar 内缺少 settings-schema.json，或后端版本过旧。
    </div>
    <div v-else class="flex flex-col gap-4">
      <div v-for="section in sections" :key="section.code" class="polls-card">
        <div class="polls-card-title">{{ section.title }}</div>
        <p v-if="section.description" class="polls-card-desc">{{ section.description }}</p>

        <div class="polls-form mt-4">
          <div v-for="field in section.fields" :key="field.key" class="polls-form-row">
            <span class="polls-form-label">{{ field.label }}</span>
            <div class="polls-form-control">
              <div v-if="field.type === 'switch'" class="flex items-center gap-3">
                <YdSwitch v-model="values[field.key] as boolean" :disabled="saving" />
                <YdTag :variant="values[field.key] ? 'default' : 'outline'">
                  {{ values[field.key] ? '已开启' : '已关闭' }}
                </YdTag>
              </div>
              <input
                v-else-if="field.type === 'number'"
                type="number"
                class="w-32 rounded-md border px-3 py-2 text-sm"
                :min="field.min"
                :max="field.max"
                :value="values[field.key]"
                @input="setNumber(field, ($event.target as HTMLInputElement).value)"
              >
              <YdInput
                v-else-if="field.type === 'tags'"
                :model-value="listText(field)"
                placeholder="逗号分隔"
                @update:model-value="setList(field, String($event))"
              />
              <YdInput
                v-else
                :model-value="String(values[field.key] ?? '')"
                @update:model-value="values[field.key] = String($event)"
              />
              <p v-if="field.help" class="polls-muted mt-1">{{ field.help }}</p>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
