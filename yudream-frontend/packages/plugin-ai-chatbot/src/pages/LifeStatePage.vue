<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { LifeStateDay, LifeStateStatus } from '../api/life-state-api'
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { YdAlert, YdButton, YdDatePicker, YdEmpty, YdForm, YdFormItem, YdLoadingOverlay, YdModal, YdPageHeader, YdPageMain, YdSelect, YdTag, YdTextarea, YdTimeline, useYdToast } from '@yudream/components'
import { useLifeStateScope } from '../composables/use-life-state-scope'
import { formatDateTime } from '../utils/format'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const { api, connectionId, channelId, connectionOptions, groupOptions, ready, error: scopeError, loading: scopeLoading, retry } = useLifeStateScope(props.sdk)
const router = useRouter(), toast = useYdToast()
const status = ref<LifeStateStatus | null>(null), day = ref<LifeStateDay | null>(null)
const selectedDate = ref<string | number | undefined>(), error = ref(''), dayError = ref('')
const loading = ref(false), dayLoading = ref(false), submitting = ref(false), open = ref(false), requirements = ref('')
const date = computed(() => typeof selectedDate.value === 'string' ? selectedDate.value : '')
const slots = computed(() => (day.value?.timeline || []).map((item, index) => ({ ...item, id: String(index), title: item.time })))
const labels: Record<LifeStateStatus['phase'], string> = { DISABLED: '已关闭', RUNNING: '生成中', FAILED: '最近生成失败', READY: '今日状态可用', EXHAUSTED: '自动尝试次数已用完', WAITING: '等待生成' }
let statusRequest = 0, dayRequest = 0, disposed = false
let timer: ReturnType<typeof setTimeout> | undefined
const causeText = (cause: unknown) => cause instanceof Error ? cause.message : '操作失败，请稍后重试'
function scheduleStatus() {
  if (timer) clearTimeout(timer)
  if (!disposed && ready.value && status.value?.enabled) timer = setTimeout(loadStatus, status.value.running ? 3000 : 60000)
}
async function loadStatus() {
  const request = ++statusRequest, connection = connectionId.value, channel = channelId.value
  if (!connection || !channel) { status.value = null; loading.value = false; return }
  error.value = ''; loading.value = !status.value
  try {
    const result = await api.status(connection, channel)
    if (disposed || request !== statusRequest) return
    const previousDate = status.value?.date
    status.value = result
    if (!date.value || date.value === previousDate) selectedDate.value = result.date
    if (date.value === result.date) day.value = result.state
  }
  catch (cause) { if (!disposed && request === statusRequest) error.value = causeText(cause) }
  finally { if (!disposed && request === statusRequest) { loading.value = false; scheduleStatus() } }
}
async function loadDay() {
  const request = ++dayRequest
  day.value = null; dayError.value = ''; dayLoading.value = false
  if (!ready.value || !date.value) return
  if (date.value === status.value?.date) { day.value = status.value.state; return }
  dayLoading.value = true
  try {
    const result = await api.day(connectionId.value, channelId.value, date.value)
    if (!disposed && request === dayRequest) day.value = result
  }
  catch (cause) { if (!disposed && request === dayRequest) dayError.value = causeText(cause) }
  finally { if (!disposed && request === dayRequest) dayLoading.value = false }
}
function disabledDate(value?: Date) {
  if (!value || !status.value) return true
  const target = `${value.getFullYear()}-${String(value.getMonth() + 1).padStart(2, '0')}-${String(value.getDate()).padStart(2, '0')}`
  const first = new Date(`${status.value.date}T00:00:00Z`)
  first.setUTCDate(first.getUTCDate() - 7)
  return target > status.value.date || target < first.toISOString().slice(0, 10)
}
async function generate() {
  if (submitting.value || !status.value?.enabled || status.value.running) return
  if (requirements.value.length > 1000) { toast.error('本次生成要求最多 1000 字符'); return }
  const connection = connectionId.value, channel = channelId.value
  submitting.value = true
  try {
    const result = await api.generate(connection, channel, requirements.value)
    if (disposed || connection !== connectionId.value || channel !== channelId.value) return
    status.value = result; selectedDate.value = result.date; day.value = result.state; open.value = false
    toast.success('已提交今天的生活状态生成任务'); scheduleStatus()
  }
  catch (cause) { if (!disposed) toast.error(causeText(cause)) }
  finally { if (!disposed) submitting.value = false }
}
function settings() { router.push({ path: '/platform/plugins/ai-chatbot/admin/life-state-settings', query: ready.value ? { connectionId: connectionId.value, channelId: channelId.value } : {} }) }
watch([connectionId, channelId], () => {
  statusRequest++; dayRequest++; if (timer) clearTimeout(timer)
  status.value = null; day.value = null; selectedDate.value = undefined; dayError.value = ''; dayLoading.value = false; open.value = false
  loadStatus()
})
watch(selectedDate, loadDay)
watch(open, value => { if (!value) requirements.value = '' })
onUnmounted(() => { disposed = true; statusRequest++; dayRequest++; if (timer) clearTimeout(timer) })
</script>

<template>
  <div class="flex h-full min-h-0 flex-col gap-4 overflow-y-auto">
    <YdPageHeader title="角色生活" description="查看机器人在当前群的日程、穿搭与生活背景。">
      <YdButton variant="outline" @click="settings">生活状态设置</YdButton>
      <YdButton :loading="submitting" :disabled="!status?.enabled || status?.running || loading || scopeLoading" @click="open = true">{{ status?.state ? '重新生成今天' : '生成今天' }}</YdButton>
    </YdPageHeader>
    <YdPageMain class="grid gap-5">
      <YdForm :model="{ connectionId, channelId, selectedDate }" layout="vertical" class="grid gap-4 sm:grid-cols-3">
        <YdFormItem label="机器人连接"><YdSelect v-model="connectionId" :options="connectionOptions" :disabled="submitting" class="w-full" placeholder="选择机器人连接" /></YdFormItem>
        <YdFormItem label="群聊"><YdSelect v-model="channelId" :options="groupOptions" :disabled="!connectionId || submitting || scopeLoading" class="w-full" allow-search placeholder="选择群聊" /></YdFormItem>
        <YdFormItem label="查看日期"><YdDatePicker v-model="selectedDate" :disabled="!status || loading" :disabled-date="disabledDate" :allow-clear="false" value-format="YYYY-MM-DD" /></YdFormItem>
      </YdForm>
      <YdAlert v-if="scopeError" variant="destructive" title="读取群聊失败"><p class="mb-3 whitespace-pre-wrap break-words">{{ scopeError }}</p><YdButton variant="outline" @click="retry">重试</YdButton></YdAlert>
      <YdAlert v-if="error" variant="destructive" title="读取状态失败"><p class="mb-3 whitespace-pre-wrap break-words">{{ error }}</p><YdButton variant="outline" @click="loadStatus">重试</YdButton></YdAlert>
      <YdEmpty v-if="!ready" title="先选择机器人和群聊" description="各群的人设与日程分别保存。" />
      <YdLoadingOverlay v-else :loading="loading || dayLoading">
        <div v-if="status" class="grid gap-5">
          <div class="flex flex-wrap items-center gap-3 text-sm">
            <YdTag :variant="status.phase === 'READY' ? 'default' : 'secondary'">{{ labels[status.phase] }}</YdTag>
            <span>{{ status.timezone }} · 当前 {{ status.currentTime }}</span>
            <span class="text-muted-foreground">今日自动尝试 {{ status.automaticAttempts }} / {{ status.maxAutomaticAttempts }}</span>
          </div>
          <YdAlert v-if="!status.enabled" title="当前群未启用角色生活状态" description="前往生活状态设置启用，并确认群聊配置已启用。" />
          <YdAlert v-if="status.error" variant="destructive" title="最近生成结果" :description="status.error" />
          <p v-if="status.nextAttemptAt && !status.state && status.automaticAttempts < status.maxAutomaticAttempts" class="text-sm text-muted-foreground">下次自动尝试不早于 {{ formatDateTime(status.nextAttemptAt) }}</p>
          <YdAlert v-if="status.automaticAttempts >= status.maxAutomaticAttempts && !status.state" title="今日自动尝试次数已用完" description="修正模型配置后，可手动生成今天的状态。" />
          <section v-if="date === status.date && status.current" class="grid gap-2 rounded border p-4">
            <h2 class="font-medium">现在 · {{ status.current.schedule }}</h2>
            <p class="text-sm">穿搭：{{ status.current.outfit || '未设定' }}</p>
            <p v-if="status.current.mood || status.current.location" class="text-sm text-muted-foreground">{{ [status.current.mood, status.current.location].filter(Boolean).join(' · ') }}</p>
          </section>
          <YdAlert v-if="dayError" variant="destructive" title="读取日程失败"><p class="mb-3 whitespace-pre-wrap break-words">{{ dayError }}</p><YdButton variant="outline" @click="loadDay">重试</YdButton></YdAlert>
          <template v-else-if="day">
            <section class="grid gap-2">
              <h2 class="text-lg font-medium">{{ day.date }} · 全天日程</h2>
              <p class="whitespace-pre-wrap break-words">{{ day.scheduleSummary }}</p>
              <p class="text-sm text-muted-foreground">{{ day.styleSummary }}</p>
              <p class="text-xs text-muted-foreground">生成于 {{ formatDateTime(day.generatedAt) }} · {{ day.timezone }}</p>
            </section>
            <YdTimeline :data="slots" compact>
              <template #default="{ item }">
                <div class="grid gap-2 pb-2">
                  <h3 class="font-medium">{{ item.time }}</h3>
                  <p class="whitespace-pre-wrap break-words">{{ item.schedule }}</p>
                  <p class="text-sm">穿搭：{{ item.outfit }}</p>
                  <p v-if="item.mood || item.location" class="text-sm text-muted-foreground">{{ [item.mood, item.location].filter(Boolean).join(' · ') }}</p>
                  <p v-if="item.note" class="whitespace-pre-wrap break-words text-sm text-muted-foreground">{{ item.note }}</p>
                </div>
              </template>
            </YdTimeline>
          </template>
          <YdEmpty v-else-if="!dayError" :title="status.running && date === status.date ? '正在生成今天的生活状态' : '该日期暂无生活状态'" description="只展示当前人设已经生成的日程，历史日期不会补生成。" />
        </div>
      </YdLoadingOverlay>
    </YdPageMain>
  </div>
  <YdModal v-model="open" :title="status?.state ? '重新生成今天的生活状态' : '生成今天的生活状态'">
    <YdForm :model="{ requirements }" layout="vertical" @submit="generate">
      <YdFormItem label="本次额外要求" extra="可选，最多 1000 字符；只影响本次生成。"><YdTextarea v-model="requirements" :rows="4" :maxlength="1000" :disabled="submitting" placeholder="例如今天休息，安排轻松一些" /></YdFormItem>
      <p class="text-sm text-muted-foreground">新状态生成成功后替换今天的日程；失败时保留原有状态。</p>
    </YdForm>
    <template #footer><YdButton variant="outline" :disabled="submitting" @click="open = false">取消</YdButton><YdButton :loading="submitting" @click="generate">提交生成</YdButton></template>
  </YdModal>
</template>
