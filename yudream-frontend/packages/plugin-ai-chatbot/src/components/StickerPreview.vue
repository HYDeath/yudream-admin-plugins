<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Sticker } from '../types'
import { YdAlert, YdButton, YdLoadingOverlay, YdModal, YdTag } from '@yudream/components'
import { onBeforeUnmount, ref, watch } from 'vue'
import { createAiChatbotApi } from '../api/ai-chatbot-api'

const props = defineProps<{ sdk: YuDreamPluginSdk, sticker: Sticker }>()
const api = createAiChatbotApi(props.sdk)
const thumbUrl = ref(''), thumbLoading = ref(false), thumbError = ref('')
const open = ref(false), fullUrl = ref(''), fullLoading = ref(false), fullError = ref('')
let thumbRequest = 0, fullRequest = 0
function releaseThumb() { thumbRequest++; if (thumbUrl.value) URL.revokeObjectURL(thumbUrl.value); thumbUrl.value = '' }
function releaseFull() { fullRequest++; if (fullUrl.value) URL.revokeObjectURL(fullUrl.value); fullUrl.value = ''; fullError.value = ''; fullLoading.value = false }
async function loadThumb() {
  releaseThumb(); thumbError.value = ''; thumbLoading.value = true
  const request = ++thumbRequest
  try {
    const response = await api.stickerThumbnail(props.sticker.id)
    if (request === thumbRequest) thumbUrl.value = URL.createObjectURL(response.data)
  }
  catch (cause) { if (request === thumbRequest) thumbError.value = cause instanceof Error ? cause.message : '缩略图读取失败' }
  finally { if (request === thumbRequest) thumbLoading.value = false }
}
async function loadFull() {
  releaseFull(); fullLoading.value = true
  const request = ++fullRequest
  try {
    const response = await api.stickerContent(props.sticker.id)
    if (request === fullRequest && open.value) fullUrl.value = URL.createObjectURL(response.data)
  }
  catch (cause) { if (request === fullRequest) fullError.value = cause instanceof Error ? cause.message : '原图读取失败' }
  finally { if (request === fullRequest) fullLoading.value = false }
}
function preview() { if (thumbError.value) loadThumb(); else open.value = true }
watch(open, value => { if (value) loadFull(); else releaseFull() })
watch(() => props.sticker.id, () => { open.value = false; releaseFull(); loadThumb() }, { immediate: true })
onBeforeUnmount(() => { releaseThumb(); releaseFull() })
</script>

<template>
  <div class="flex flex-col items-center gap-1">
    <YdButton variant="outline" class="h-20 w-20 shrink-0 overflow-hidden p-1" :disabled="thumbLoading" :aria-label="thumbError ? `重试加载 ${sticker.name} 的缩略图` : `预览表情包 ${sticker.name}`" :title="thumbError || `点击查看 ${sticker.name} 原图`" @click="preview">
      <img v-if="thumbUrl && !thumbError" :src="thumbUrl" :alt="sticker.name" class="h-full w-full object-contain" @error="thumbError = '缩略图加载失败，点击重试'" />
      <span v-else class="text-xs">{{ thumbLoading ? '加载中…' : thumbError ? '加载失败，重试' : '预览' }}</span>
    </YdButton>
    <YdTag v-if="sticker.contentType === 'image/gif'" variant="secondary">GIF 动图</YdTag>
  </div>
  <YdModal v-model="open" :title="sticker.name">
    <YdLoadingOverlay :loading="fullLoading">
      <div class="flex min-h-48 items-center justify-center">
        <img v-if="fullUrl && !fullError" :src="fullUrl" :alt="`${sticker.name} 原图`" class="max-h-[65vh] max-w-full object-contain" @error="fullError = '原图加载失败，请重试'" />
        <YdAlert v-else-if="fullError" variant="destructive" title="预览失败" :description="fullError"><YdButton variant="outline" @click="loadFull">重试</YdButton></YdAlert>
        <p v-else class="text-sm text-muted-foreground">正在加载原图…</p>
      </div>
    </YdLoadingOverlay>
    <p v-if="sticker.contentType === 'image/gif'" class="mt-3 text-xs text-muted-foreground">原始 GIF 动画 · {{ sticker.frameCount }} 帧</p>
    <template #footer><YdButton variant="outline" @click="open = false">关闭</YdButton></template>
  </YdModal>
</template>
