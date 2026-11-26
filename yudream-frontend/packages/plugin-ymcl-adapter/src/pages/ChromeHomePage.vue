<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import {
  YdButton, YdForm, YdFormItem, YdIcon, YdFileUpload, YdInput,
  YdLoadingOverlay, YdNumberField, YdPageHeader, YdSelect, YdSettingsLayout,
  YdSettingsSection, YdSlider, YdSwitch, YdTextarea, useYdModal, useYdToast,
} from '@yudream/components'
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import JsonViewDrawer from '../components/JsonViewDrawer.vue'
import HomeBackgroundsEditor from '../components/HomeBackgroundsEditor.vue'
import ServerBackgroundsEditor from '../components/ServerBackgroundsEditor.vue'
import { MAX_HOME_SLIDES, MAX_HOME_VIDEO_MB } from '../composables/home-landing'
import { useYmclAdapter } from '../composables/useYmclAdapter'
import { formatTime } from '../composables/ymcl-protocol'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const model = useYmclAdapter(props.sdk)
const modal = useYdModal()
const toast = useYdToast()
const router = useRouter()
const jsonDrawer = ref(false)
const activeSection = ref('welcome')
const selectedSlideId = ref('')
const audioUploading = ref(false)
const musicFiles = ref<{
  name: string
  size: number
  url?: string
  status?: 'uploading' | 'success' | 'error'
  progress?: number
  file?: File
}[]>([])
const sectionList = [
  { label: '欢迎与快捷启动', value: 'welcome' },
  { label: '背景轮播', value: 'background' },
  { label: '大区背景', value: 'servers' },
  { label: '域焦点', value: 'focus' },
  { label: '背景音乐', value: 'music' },
  { label: '卡片与托管', value: 'cards' },
]
const landing = computed(() => model.homeForm.landing)
const disabled = computed(() => !model.canDesign || !model.homeLoaded || model.loading || model.saving)
const valid = computed(() =>
  landing.value.slides.length <= MAX_HOME_SLIDES
  && landing.value.slides.every(slide => Boolean(slide.image || slide.video))
  && Number.isFinite(landing.value.interval) && landing.value.interval >= 3 && landing.value.interval <= 60
  && Number.isFinite(landing.value.overlay) && landing.value.overlay >= 0 && landing.value.overlay <= 85
  && Number.isFinite(landing.value.music.volume) && landing.value.music.volume >= 0 && landing.value.music.volume <= 100,
)
const managed = computed(() => landing.value.enabled || model.homeForm.cards.length > 0)
const selectedSlide = computed(() =>
  landing.value.slides.find(slide => slide.id === selectedSlideId.value) || landing.value.slides[0],
)
const slideOptions = computed(() => landing.value.slides.map((slide, index) => ({
  label: `${slide.video ? '视频' : '图片'} ${index + 1}${slide.title ? ` · ${slide.title}` : ''}`,
  value: slide.id,
})))
const dimming = computed({
  get: () => [landing.value.overlay],
  set: (value: number[] | undefined) => { landing.value.overlay = value?.[0] ?? 35 },
})
const volume = computed({
  get: () => [landing.value.music.volume],
  set: (value: number[] | undefined) => { landing.value.music.volume = value?.[0] ?? 35 },
})
const serverOptions = computed(() => {
  const options = model.servers.filter(server => server.serverId).map(server => ({
    value: server.serverId!, label: server.name || server.serverId!,
  }))
  if (landing.value.featuredServerId && !options.some(server => server.value === landing.value.featuredServerId)) {
    options.push({ value: landing.value.featuredServerId, label: '已配置的服务器（当前不可用）' })
  }
  return [{ value: '', label: '首个可用服务器' }, ...options]
})
const backgroundServers = computed(() => {
  const options = model.servers.filter(server => server.serverId).map(server => ({
    value: server.serverId!, label: server.name || server.serverId!,
  }))
  for (const id of Object.keys(landing.value.serverBackgrounds)) {
    if (!options.some(server => server.value === id)) options.push({ value: id, label: `已配置的大区（当前不可用）· ${id}` })
  }
  return options
})
const sourceOptions = computed(() => {
  const options = (model.manifest?.data_sources || []).map(source => ({
    value: source.id,
    label: source.title || source.name || source.label
      || model.manifest?.pages.find(page => page.data_source === source.id)?.title || source.id,
  }))
  for (const id of landing.value.focusSources) {
    if (!options.some(source => source.value === id)) options.push({ value: id, label: `当前不可用：${id}` })
  }
  return options
})

watch(() => model.homeForm.landing, () => {
  if (model.homeLoaded) model.homeDirty = true
}, { deep: true, flush: 'sync' })
watch(() => landing.value.music.url, (url) => {
  if (url && musicFiles.value.some(file => file.url === url)) return
  musicFiles.value = url
    ? [{ name: landing.value.music.title || '背景音乐', size: 0, url, status: 'success' }]
    : []
}, { immediate: true })
watch(musicFiles, (files) => {
  if (!files.length && !audioUploading.value) landing.value.music.url = ''
}, { deep: true })

function validateMusic(file: File) {
  if (!/\.(mp3|ogg|wav)$/i.test(file.name)) {
    toast.error('请选择 MP3、OGG 或 WAV 音频')
    return false
  }
  if (file.size === 0 || file.size > 30 * 1024 * 1024) {
    toast.error('请选择非空且不超过 30 MB 的文件')
    return false
  }
  return true
}

async function uploadMusic({ file }: { file: File }) {
  audioUploading.value = true
  try { return await model.uploadHomeMedia('audio', file) }
  finally { audioUploading.value = false }
}

function musicUploaded(response: unknown, file: File) {
  if (typeof response !== 'string' || !response) return
  landing.value.music.url = response
  if (!landing.value.music.title) landing.value.music.title = file.name.replace(/\.[^.]+$/, '')
}

function uploadedUrl(response: unknown) {
  return typeof response === 'string' ? response : ''
}

function confirmClear() {
  modal.confirm({
    title: '清除首页托管',
    content: '域首页、背景轮播、音乐及卡片布局都会移除，成员将使用启动器默认首页。已上传的媒体文件会保留。',
    beforeClose: async (action, done) => {
      if (model.saving || model.homeUploading) return
      if (action !== 'confirm' || await model.clearHome()) done()
    },
  })
}

function refreshHome() {
  if (!model.homeDirty) {
    void model.loadHome()
    return
  }
  modal.confirm({
    title: '放弃未发布的修改？',
    content: '刷新会重新加载已发布的域首页，当前未发布的修改将丢失。',
    beforeClose: async (action, done) => {
      if (action === 'confirm') await model.loadHome()
      done()
    },
  })
}

onMounted(() => { void model.loadHome() })
</script>

<template>
  <section class="min-h-full bg-card">
    <YdPageHeader title="域首页" description="统一配置域焦点、快捷启动、背景轮播和音乐，发布后对域内成员生效。" class="mb-0">
      <YdButton variant="outline" :loading="model.loading" :disabled="model.saving || model.homeUploading > 0" @click="refreshHome">刷新</YdButton>
      <YdButton :loading="model.saving" :disabled="disabled || !model.homeDirty || !valid || model.homeUploading > 0 || musicFiles.some(file => file.status === 'error')" @click="model.saveHome()">
        <YdIcon name="i-ri:save-line" />发布域首页
      </YdButton>
    </YdPageHeader>
    <p v-if="model.homeDirty" class="ymcl-muted">有未发布的修改</p>
    <p v-if="model.homeChoicesFailed" class="ymcl-muted">服务器或域焦点选项加载失败。已配置的选择会保留，可刷新重试。</p>
    <p v-if="!model.loading && !model.homeLoaded" class="ymcl-muted">无法加载首页配置，请点击刷新重试。</p>
    <YdLoadingOverlay :loading="model.loading">
      <YdForm v-if="model.homeLoaded" :model="landing" :disabled="disabled">
        <YdSettingsLayout v-model="activeSection" :list="sectionList" surface width-class="max-w-[960px]">
          <template #welcome>
            <YdSettingsSection title="欢迎与快捷启动">
              <YdFormItem label="启用域首页" field="enabled" extra="关闭后沿用卡片首页；现有轮播、焦点和音乐配置会保留。"><YdSwitch v-model="landing.enabled" :disabled="disabled" /></YdFormItem>
              <YdFormItem label="欢迎标题" field="title"><YdInput v-model="landing.title" placeholder="留空使用域名称" :maxlength="120" :disabled="disabled" /></YdFormItem>
              <YdFormItem label="欢迎说明" field="description"><YdTextarea v-model="landing.description" placeholder="介绍你的域与社区" :maxlength="500" :disabled="disabled" /></YdFormItem>
              <YdFormItem label="默认服务器" field="featuredServerId"><YdSelect v-model="landing.featuredServerId" :options="serverOptions" placeholder="首个可用服务器" :disabled="disabled" /></YdFormItem>
            </YdSettingsSection>
          </template>
          <template #background>
            <YdSettingsSection title="背景轮播" :description="`最多 12 项，图片与视频可混合排序。图片不超过 10 MB，MP4 / WebM 视频不超过 ${MAX_HOME_VIDEO_MB} MB。视频在启动器中静音播放，播完后切换下一项。`">
              <YdFormItem label="背景图片与视频" field="slides">
                <HomeBackgroundsEditor v-model="landing.slides" :disabled="disabled" :upload="model.uploadHomeMedia" />
              </YdFormItem>
              <YdFormItem label="轮播文案" field="copyMode" extra="统一文案使用欢迎标题与说明；独立文案随背景切换，留空时使用欢迎文案。切换模式会保留已填写内容。"><YdSelect v-model="landing.copyMode" :options="[{ label: '全部背景使用统一文案', value: 'shared' }, { label: '每项背景独立介绍', value: 'individual' }]" :disabled="disabled" /></YdFormItem>
              <template v-if="landing.copyMode === 'shared'">
                <YdFormItem label="统一标题"><YdInput v-model="landing.title" placeholder="留空使用域名称" :maxlength="120" :disabled="disabled" /></YdFormItem>
                <YdFormItem label="统一介绍"><YdTextarea v-model="landing.description" placeholder="所有轮播图展示相同介绍" :maxlength="500" :disabled="disabled" /></YdFormItem>
              </template>
              <template v-else-if="selectedSlide">
                <YdFormItem v-if="slideOptions.length > 1" label="背景文案"><YdSelect :model-value="selectedSlide.id" :options="slideOptions" :disabled="disabled" @update:model-value="selectedSlideId = String($event || '')" /></YdFormItem>
                <YdFormItem label="背景标题（可选）"><YdInput v-model="selectedSlide.title" placeholder="留空使用欢迎标题" :maxlength="120" :disabled="disabled" /></YdFormItem>
                <YdFormItem label="背景说明（可选）"><YdTextarea v-model="selectedSlide.description" placeholder="留空使用欢迎说明" :maxlength="500" :disabled="disabled" /></YdFormItem>
              </template>
              <YdFormItem label="图片轮播间隔（秒）" field="interval" extra="仅用于图片，视频始终在播放结束后切换。"><YdNumberField v-model="landing.interval" :min="3" :max="60" :step="1" :disabled="disabled" /></YdFormItem>
              <YdFormItem :label="`背景暗化 · ${landing.overlay}%`" field="overlay"><YdSlider v-model="dimming" :min="0" :max="85" :step="1" :disabled="disabled" class="max-w-sm" /></YdFormItem>
            </YdSettingsSection>
          </template>
          <template #servers>
            <YdSettingsSection title="大区背景" :description="`每个大区可设置独立背景图，可选再加一段视频（图片不超过 10 MB，MP4 / WebM 不超过 ${MAX_HOME_VIDEO_MB} MB）。启动器切换大区时随之切换并缓存到本地，未设置的大区使用上面的背景轮播。`">
              <YdFormItem label="各大区背景" field="serverBackgrounds">
                <ServerBackgroundsEditor v-model="landing.serverBackgrounds" :servers="backgroundServers" :disabled="disabled" :upload="model.uploadHomeMedia" />
              </YdFormItem>
            </YdSettingsSection>
          </template>
          <template #focus>
            <YdSettingsSection title="域焦点" description="可聚合 MC 新闻、域公告及其他域数据源，成员只看到有权限访问的内容。">
              <YdFormItem label="焦点来源" field="focusSources"><YdSelect v-model="landing.focusSources" multiple :options="sourceOptions" :allow-search="true" placeholder="选择域焦点来源" :disabled="disabled" /></YdFormItem>
              <p v-if="!sourceOptions.length" class="ymcl-muted">当前域没有可用的数据源。</p>
              <YdButton variant="outline" @click="router.push('/platform/plugins/ymcl-adapter/admin/announcements')">管理域公告列表</YdButton>
            </YdSettingsSection>
          </template>
          <template #music>
            <YdSettingsSection title="背景音乐" description="上传 MP3、OGG 或 WAV，单个文件不超过 30 MB。移除文件后，发布即可关闭背景音乐。">
              <YdFormItem label="音乐文件"><YdFileUpload v-model="musicFiles" :max="1" :disabled="disabled || audioUploading" description="上传背景音乐" :before-upload="validateMusic" :http-request="uploadMusic" :after-upload="uploadedUrl" @on-success="musicUploaded" /></YdFormItem>
              <audio v-if="landing.music.url" :key="landing.music.url" :src="landing.music.url" controls preload="none" class="mb-4 w-full max-w-md" />
              <YdFormItem label="曲目名称" field="music.title"><YdInput v-model="landing.music.title" placeholder="上传后自动使用文件名" :maxlength="120" :disabled="disabled" /></YdFormItem>
              <YdFormItem label="进入首页时自动播放" field="music.autoplay" extra="自动播放受设备限制时，成员可点击播放。"><YdSwitch v-model="landing.music.autoplay" :disabled="disabled" /></YdFormItem>
              <YdFormItem :label="`默认音量 · ${landing.music.volume}%`" field="music.volume"><YdSlider v-model="volume" :min="0" :max="100" :step="1" :disabled="disabled" class="max-w-sm" /></YdFormItem>
            </YdSettingsSection>
          </template>
          <template #cards>
            <YdSettingsSection title="卡片与托管" description="关闭域首页时，成员看到原有卡片首页。">
              <YdFormItem label="锁定卡片布局" extra="开启后，成员无法自行调整卡片顺序和显示状态。"><YdSwitch v-model="model.homeForm.locked" :disabled="disabled" @update:model-value="model.homeDirty = true" /></YdFormItem>
              <div v-for="(card, index) in model.homeForm.cards" :key="index" class="ymcl-home-card"><span>{{ index + 1 }}.</span><strong>{{ card.title || card.type || '未命名卡片' }}</strong></div>
              <p class="ymcl-muted">最后更新：{{ formatTime(model.homeForm.updatedAt) }}</p>
              <div class="flex flex-wrap gap-2"><YdButton variant="outline" @click="jsonDrawer = true">查看首页 JSON</YdButton><YdButton variant="destructive" :disabled="disabled || !managed || model.homeUploading > 0" @click="confirmClear">清除托管</YdButton></div>
            </YdSettingsSection>
          </template>
        </YdSettingsLayout>
      </YdForm>
    </YdLoadingOverlay>
    <JsonViewDrawer v-model="jsonDrawer" title="域首页 JSON" :payload="model.homeForm" />
  </section>
</template>
