<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdForm, YdFormItem, YdInputTag, YdNumberField, YdPageHeader, YdSettingsLayout, YdSettingsSection, YdSwitch, useYdToast } from '@yudream/components'
import { onMounted, ref } from 'vue'
import { createAdminApi } from '../api/admin-api'
import { errorMessage } from '../api/bili-api'
import type { SettingSchema, TripleMeta } from '../types'
import VideoInfoPanel from './VideoInfoPanel.vue'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAdminApi(props.sdk), toast = useYdToast()
const values = ref<TripleMeta | null>(null), schema = ref<SettingSchema | null>(null)
const activeSection = ref('verification'), saving = ref(false), error = ref(''), blockedUntil = ref('')
const videoPanel = ref<{ load: () => Promise<void> }[]>([])
async function load() {
  try { const [definition, current] = await Promise.all([api.schema(), api.settings()]); schema.value = definition; values.value = current.values; blockedUntil.value = current.upstream.blockedUntil || '' }
  catch (e) { error.value = errorMessage(e) }
}
async function save() {
  if (!values.value || saving.value) return
  saving.value = true
  try { await api.save(values.value); toast.success('三连设置已保存'); error.value = ''; await videoPanel.value[0]?.load() }
  catch (e) { error.value = errorMessage(e) }
  finally { saving.value = false }
}
function setNumber(key: keyof TripleMeta, value: number) { if (values.value) Object.assign(values.value, { [key]: value }) }
onMounted(load)
</script>
<template>
  <div class="min-h-full bg-card">
    <YdPageHeader title="三连设置" description="配置指定视频、会话有效期和请求保护。设置保存后立即生效。"><YdButton :loading="saving" :disabled="!values" @click="save">保存设置</YdButton></YdPageHeader>
    <YdAlert v-if="error" title="设置未保存" :description="error" />
    <YdAlert v-if="Number(blockedUntil) > Date.now()" title="B站服务正在冷却" :description="`下次可请求时间：${new Date(Number(blockedUntil)).toLocaleString()}`" />
    <YdSettingsLayout v-if="schema && values" v-model="activeSection" :list="schema.sections.map(s => ({ label: s.title, value: s.code }))" surface scroll>
      <template v-for="section in schema.sections" :key="section.code" #[section.code]>
        <YdSettingsSection :title="section.title">
          <YdForm :model="values" layout="vertical">
            <YdFormItem v-for="field in section.fields" :key="field.key" :label="field.label" :extra="field.help" :field="field.key">
              <YdSwitch v-if="field.type === 'switch'" :model-value="Boolean(values[field.key])" @update:model-value="Object.assign(values, { [field.key]: $event })" :disabled="saving" />
              <YdInputTag v-else-if="field.type === 'tags'" v-model="values.bvids" placeholder="输入 BVID 后按回车" :disabled="saving" />
              <YdNumberField v-else :model-value="Number(values[field.key])" :min="field.min" :max="field.max" :disabled="saving" @update:model-value="setNumber(field.key, $event)" />
            </YdFormItem>
          </YdForm>
          <VideoInfoPanel v-if="section.fields.some(field => field.type === 'tags')" ref="videoPanel" :sdk="props.sdk" />
        </YdSettingsSection>
      </template>
    </YdSettingsLayout>
  </div>
</template>
