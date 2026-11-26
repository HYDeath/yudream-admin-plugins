<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AiProviderOption, MediaSettings } from '../types'
import { computed, onMounted, reactive, ref } from 'vue'
import { YdAlert, YdButton, YdForm, YdFormItem, YdInput, YdLoadingOverlay, YdNumberField, YdPageHeader, YdSelect, YdSettingsLayout, YdSettingsSection, YdSwitch, useYdToast } from '@yudream/components'
import { createAiChatbotApi } from '../api/ai-chatbot-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAiChatbotApi(props.sdk)
const toast = useYdToast()
const loading = ref(true), saving = ref(false), error = ref(''), active = ref('vision')
const providers = ref<AiProviderOption[]>([])
const providerOptions = computed(() => providers.value.filter(p => p.models?.some(m => m.vision === true)).map(p => ({ label: p.name || p.code, value: p.code })))
const modelOptions = computed(() => (providers.value.find(p => p.code === form.visionProviderCode)?.models ?? []).filter(m => m.vision === true).map(m => ({ label: m.name || m.code, value: m.code })))
const catalogNotice = computed(() => {
  if (loading.value || error.value || providerOptions.value.length) return ''
  if (!providers.value.length) return '系统 AI 目录为空，请在系统 AI 设置中启用端点并配置支持视觉的聊天模型。'
  const models = providers.value.flatMap(p => p.models ?? [])
  if (models.length && models.every(m => typeof m.vision !== 'boolean')) return '当前宿主的 AI 模型目录未提供视觉能力标记，请升级宿主至 1.14.1 或更高版本后重新加载。'
  return '暂无支持视觉的系统模型，请在系统 AI 设置中为对应聊天模型开启“支持视觉”，保存后重新加载。'
})
const selectedVisionModelAvailable = computed(() => modelOptions.value.some(m => m.value === form.visionModelCode))
const form = reactive<MediaSettings>({ visionEnabled: false, visionProviderCode: '', visionModelCode: '', gifStrategy: 'ALL', maxGifFrames: 48, maxImagesPerMessage: 3, imageSearchEnabled: false, searchProvider: 'commons', searchEndpoint: '' })
const sections = [{ label: '图片识别', value: 'vision' }, { label: '图片搜索', value: 'search' }]
async function load() {
  loading.value = true; error.value = ''
  try {
    const [settings, available] = await Promise.all([api.mediaSettings(), api.aiProviders()])
    Object.assign(form, settings); providers.value = available
  }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '媒体设置加载失败' }
  finally { loading.value = false }
}
async function save() {
  if (saving.value || loading.value || error.value) return
  if (form.visionEnabled && !selectedVisionModelAvailable.value) {
    toast.error('请选择可用的系统 AI 端点和视觉模型')
    return
  }
  saving.value = true
  try {
    Object.assign(form, await api.saveMediaSettings({ ...form }))
    toast.success('媒体设置已保存')
  }
  catch (cause) { toast.error(cause instanceof Error ? cause.message : '保存失败') }
  finally { saving.value = false }
}
onMounted(load)
</script>

<template>
  <div class="settings-page-shell">
    <YdPageHeader title="机器人媒体设置" description="配置图片识别和公开图片搜索，各群再单独决定是否启用。">
      <YdButton variant="outline" :disabled="loading || saving" @click="load">重新加载</YdButton>
      <YdButton :loading="saving" :disabled="loading || !!error || (form.visionEnabled && !selectedVisionModelAvailable)" @click="save">保存配置</YdButton>
    </YdPageHeader>
    <YdAlert v-if="error" variant="destructive" title="读取失败" :description="error"><YdButton variant="outline" @click="load">重试</YdButton></YdAlert>
    <YdLoadingOverlay :loading="loading">
      <YdSettingsLayout v-model="active" :list="sections" surface scroll width-class="max-w-[880px]">
        <template #vision>
          <YdSettingsSection title="图片、GIF 与自动表情筛选" description="识别画面并结合群聊上下文理解情绪与用法，自动筛选可入库的低风险表情。">
            <YdAlert v-if="catalogNotice" title="视觉模型暂不可选" :description="catalogNotice" />
            <YdForm :model="form" layout="vertical">
              <YdFormItem label="启用视觉识别"><YdSwitch v-model="form.visionEnabled" :disabled="saving" aria-label="启用视觉识别" /></YdFormItem>
              <YdFormItem label="系统 AI 端点" field="visionProviderCode" extra="使用官方 AI 能力统一管理模型、密钥和额度。历史独立接口配置需要重新选择系统模型。">
                <YdSelect v-model="form.visionProviderCode" :options="providerOptions" :disabled="saving" placeholder="选择支持视觉的系统端点" @update:model-value="form.visionModelCode = ''" />
              </YdFormItem>
              <YdFormItem label="视觉模型" field="visionModelCode">
                <YdSelect v-model="form.visionModelCode" :options="modelOptions" :disabled="saving || !form.visionProviderCode" placeholder="选择视觉模型" />
              </YdFormItem>
              <YdAlert v-if="!loading && !error && !catalogNotice && form.visionModelCode && !selectedVisionModelAvailable" title="已选视觉模型不可用" description="端点或模型配置已变更，请重新选择系统 AI 端点和视觉模型。" />
              <div class="grid gap-4 md:grid-cols-2">
                <YdFormItem label="GIF 识别方式"><YdSelect v-model="form.gifStrategy" :disabled="saving" :options="[{ label: '逐帧识别', value: 'ALL' }, { label: '均匀采样', value: 'SAMPLE' }]" /></YdFormItem>
                <YdFormItem label="最多识别帧数"><YdNumberField v-model="form.maxGifFrames" :min="1" :max="120" :disabled="saving" /></YdFormItem>
                <YdFormItem label="每次回复最多识别图片数"><YdNumberField v-model="form.maxImagesPerMessage" :min="1" :max="5" :disabled="saving" /></YdFormItem>
              </div>
              <YdAlert title="动图识别范围" description="逐帧模式会识别上限内的每一帧，超过上限会说明无法完整识别；采样模式在帧数允许时覆盖首尾和中间画面，并注明实际识别帧数。每批最多 32 帧，经系统多模态接口识别并汇总。上述帧数与图片条数用于回复识图。自动收集会遍历全部收到的附件，并检查 GIF 全部帧；任一帧有风险、判断不确定或超过解码预算时自动舍弃。原始 GIF 会保留用于发送。图片不超过 8 MiB，过大尺寸或过长动图会被拒绝。" />
            </YdForm>
          </YdSettingsSection>
        </template>
        <template #search>
          <YdSettingsSection title="公开图片搜索" description="用户明确要求搜图时检索候选，由回复选择相关图片发送。">
            <YdForm :model="form" layout="vertical">
              <YdFormItem label="启用图片搜索"><YdSwitch v-model="form.imageSearchEnabled" :disabled="saving" aria-label="启用图片搜索" /></YdFormItem>
              <YdFormItem label="搜索来源"><YdSelect v-model="form.searchProvider" :disabled="saving" :options="[{ label: 'Wikimedia Commons（无需密钥）', value: 'commons' }, { label: '自建 SearXNG', value: 'searxng' }]" /></YdFormItem>
              <YdFormItem v-if="form.searchProvider === 'searxng'" label="SearXNG 公网地址" extra="填写实例根地址；实例需要启用 JSON 格式和图片分类。"><YdInput v-model="form.searchEndpoint" :disabled="saving" placeholder="https://搜索实例域名" /></YdFormItem>
              <YdAlert title="按群开启" description="保存后还需在群聊配置中开启图片搜索。Commons 候选携带许可说明；SearXNG 使用严格安全搜索。实际发送前会下载并校验图片，最多发送两张。" />
            </YdForm>
          </YdSettingsSection>
        </template>
      </YdSettingsLayout>
    </YdLoadingOverlay>
  </div>
</template>
