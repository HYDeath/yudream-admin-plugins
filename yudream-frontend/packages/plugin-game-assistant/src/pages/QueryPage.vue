<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { GameResult } from '../types'
import { computed, onBeforeUnmount, ref } from 'vue'
import { YdAlert, YdButton, YdEmpty, YdForm, YdFormItem, YdInput, YdLoadingOverlay, YdPageHeader, YdPageMain, YdSelect } from '@yudream/components'
import { createGameAssistantApi } from '../api/game-assistant-api'
import { countries } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createGameAssistantApi(props.sdk)
const platform = ref('steam'), game = ref(''), mode = ref('summary'), country = ref('CN')
const result = ref<GameResult | null>(null), error = ref(''), loading = ref(false)
const image = ref(''), imageError = ref(''), imageLoading = ref(false)
const appId = computed(() => typeof result.value?.data.appId === 'string' ? result.value.data.appId : '')
let active = true
function clearImage() { if (image.value) URL.revokeObjectURL(image.value); image.value = ''; imageError.value = '' }
function reset() { result.value = null; error.value = ''; clearImage() }
async function query() {
  if (loading.value || imageLoading.value) return
  if (platform.value === 'steam' && !game.value.trim()) { error.value = '请输入游戏名、AppID 或详情链接'; return }
  loading.value = true; error.value = ''; clearImage()
  try {
    const next = platform.value === 'steam' ? await api.steam(game.value.trim(), mode.value, country.value) : await api.epic(country.value)
    if (active) result.value = next
  }
  catch (cause) { if (active) error.value = cause instanceof Error ? cause.message : '查询失败，请稍后重试' }
  finally { if (active) loading.value = false }
}
async function preview() {
  if (!appId.value || imageLoading.value || loading.value) return
  imageLoading.value = true; imageError.value = ''
  try {
    const { data: blob } = await api.screenshot(appId.value)
    if (active) { clearImage(); image.value = URL.createObjectURL(blob) }
  }
  catch (cause) { if (active) imageError.value = cause instanceof Error ? cause.message : '详情截图暂时不可用' }
  finally { if (active) imageLoading.value = false }
}
onBeforeUnmount(() => { active = false; clearImage() })
</script>

<template>
  <div class="ga-page">
    <YdPageHeader title="游戏助手" description="查询 Steam 价格与资料、小黑盒游戏详情，以及 Epic 免费游戏。" />
    <YdPageMain>
      <div class="ga-content">
        <YdForm :model="{ platform, game, mode, country }" layout="vertical" @submit="query">
          <div class="ga-fields">
            <YdFormItem label="查询平台"><YdSelect v-model="platform" :disabled="loading || imageLoading" :options="[{ label: 'Steam / 小黑盒', value: 'steam' }, { label: 'Epic 免费游戏', value: 'epic' }]" @update:model-value="reset" /></YdFormItem>
            <YdFormItem label="地区"><YdSelect v-model="country" :options="countries" :disabled="loading || imageLoading" /></YdFormItem>
            <YdFormItem v-if="platform === 'steam'" label="查询内容"><YdSelect v-model="mode" :disabled="loading || imageLoading" :options="[{ label: '当前价与史低', value: 'summary' }, { label: '促销历史', value: 'history' }, { label: '全球区价', value: 'regions' }, { label: '资料与在线人数', value: 'info' }]" /></YdFormItem>
          </div>
          <YdFormItem v-if="platform === 'steam'" label="游戏名、AppID 或详情链接"><YdInput v-model="game" :disabled="loading || imageLoading" placeholder="例如：艾尔登法环、1245620 或商店链接" @keydown.enter.prevent="query" /></YdFormItem>
          <YdButton :loading="loading" :disabled="imageLoading" @click="query">查询</YdButton>
        </YdForm>
        <YdAlert v-if="error" variant="destructive" title="查询失败" :description="error" />
        <YdLoadingOverlay :loading="loading">
          <section v-if="result" class="ga-result" aria-live="polite">
            <pre>{{ result.text }}</pre>
            <YdButton v-if="appId" variant="outline" :loading="imageLoading" :disabled="loading" @click="preview">查看小黑盒详情截图</YdButton>
          </section>
          <YdEmpty v-else description="选择平台开始查询；群聊也可使用 /steamprice、/小黑盒 和 /epic。" />
        </YdLoadingOverlay>
        <YdAlert v-if="imageError" variant="destructive" title="截图暂时不可用" :description="imageError" />
        <img v-if="image" :src="image" alt="小黑盒游戏详情页截图" class="ga-preview">
      </div>
    </YdPageMain>
  </div>
</template>
