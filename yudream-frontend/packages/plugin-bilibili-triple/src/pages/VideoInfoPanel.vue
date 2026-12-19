<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdInput, useYdToast } from '@yudream/components'
import { onMounted, ref } from 'vue'
import { createAdminApi } from '../api/admin-api'
import { errorMessage } from '../api/bili-api'
import type { VideoInfo } from '../types'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAdminApi(props.sdk), toast = useYdToast()
const videos = ref<VideoInfo[]>([]), busy = ref(''), error = ref('')
async function load() {
  try { videos.value = (await api.videos()).videos; error.value = '' }
  catch (e) { error.value = errorMessage(e) }
}
async function save(video: VideoInfo) {
  if (busy.value) return
  busy.value = video.bvid
  try {
    const { bvid, title, owner, cover } = video
    const fresh = (await api.saveVideo({ bvid, title, owner, cover })).videos.find(item => item.bvid === bvid)
    if (fresh) Object.assign(video, fresh)
    toast.success('视频信息已保存'); error.value = ''
  }
  catch (e) { error.value = errorMessage(e) }
  finally { busy.value = '' }
}
function pick(video: VideoInfo, event: Event) {
  const input = event.target as HTMLInputElement, file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!/^image\/(?:jpeg|png|webp)$/.test(file.type) || file.size > 300_000) { error.value = '封面只支持 JPG、PNG、WebP，最大 300 KB'; return }
  const reader = new FileReader()
  reader.onload = () => { video.cover = String(reader.result); error.value = '' }
  reader.readAsDataURL(file)
}
const preview = (video: VideoInfo) => video.cover.startsWith('data:') ? video.cover : video.shown.cover
defineExpose({ load })
onMounted(load)
</script>
<template>
  <section class="bili-videos" aria-label="视频展示信息">
    <h3>玩家看到的视频信息</h3>
    <p>B站可能拦截服务器读取视频信息，建议在这里填好。留空的项会自动获取。新增的 BVID 先点右上角「保存设置」再填写。</p>
    <YdAlert v-if="error" title="视频信息未保存" :description="error" />
    <div v-for="video in videos" :key="video.bvid" class="bili-video">
      <div class="bili-cover"><img v-if="preview(video)" :src="preview(video)" alt=""><span v-else>暂无封面</span></div>
      <div class="bili-fields">
        <b>{{ video.bvid }}</b>
        <YdInput v-model="video.title" :placeholder="video.shown.title || '视频标题'" aria-label="视频标题" />
        <YdInput v-model="video.owner" :placeholder="video.shown.owner || 'UP 主名称'" aria-label="UP 主名称" />
        <YdInput v-if="!video.cover.startsWith('data:')" v-model="video.cover" placeholder="B站封面图片地址，或在下面上传" aria-label="封面地址" />
        <div class="bili-actions">
          <label class="bili-file">上传封面<input type="file" accept="image/jpeg,image/png,image/webp" @change="pick(video, $event)"></label>
          <YdButton v-if="video.cover" variant="ghost" @click="video.cover = ''">清除封面</YdButton>
          <YdButton :loading="busy === video.bvid" @click="save(video)">保存视频信息</YdButton>
        </div>
      </div>
    </div>
  </section>
</template>
