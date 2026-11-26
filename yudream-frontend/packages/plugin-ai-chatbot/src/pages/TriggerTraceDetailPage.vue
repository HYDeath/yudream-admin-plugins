<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import type { TriggerTraceDetail } from '../api/trigger-trace-api'
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { YdAlert, YdButton, YdDescriptions, YdEmpty, YdLoadingOverlay, YdPageHeader, YdPageMain, YdResult, YdTag, YdTimeline } from '@yudream/components'
import { createTriggerTraceApi, fieldLabels, fieldValue, modeLabel, outcomeLabel, outcomeVariant, reasonLabel } from '../api/trigger-trace-api'
import { formatDateTime } from '../utils/format'

const props = defineProps<{ sdk: YuDreamPluginSdk; route?: RouteLocationNormalizedLoaded }>()
const route = useRoute(), router = useRouter(), api = createTriggerTraceApi(props.sdk)
const detail = ref<TriggerTraceDetail | null>(null), error = ref(''), loading = ref(false)
let disposed = false, requestId = 0, timer: ReturnType<typeof setTimeout> | undefined
const id = computed(() => { const value = (props.route || route).query.id; return typeof value === 'string' ? value : '' })
const info = computed(() => {
  const row = detail.value?.summary
  if (!row) return []
  return [
    { label: '触发模式', value: modeLabel(row.mode) }, { label: '结果依据', value: reasonLabel(row.reason) },
    { label: '机器人连接', value: row.connectionId }, { label: '群聊', value: row.channelId },
    { label: '合并消息数', value: row.batchSize }, { label: '已确认发送', value: `${row.sentMessages} 条` },
    { label: '开始时间', value: formatDateTime(row.startedAt) }, { label: '处理耗时', value: `${(Number(row.durationMillis) / 1000).toFixed(1)} 秒` },
    { label: '追踪 ID', value: row.traceId || '本轮未调用 AI' }, { label: '记录 ID', value: row.id },
  ]
})
const stages = computed(() => (detail.value?.stages || []).map((row, index) => ({ ...row, id: `${row.code}-${index}`, title: row.description })))
const stageFields = (data: Record<string, unknown>) => Object.entries(data).map(([key, value]) => ({ label: fieldLabels[key] || key, value: fieldValue(key, value), valueClass: 'whitespace-pre-wrap break-words' }))
function schedule() {
  if (timer) clearTimeout(timer)
  if (!disposed && detail.value?.summary.outcome === 'RUNNING') timer = setTimeout(() => {
    if (document.visibilityState === 'visible') void load(true)
    else schedule()
  }, 3000)
}
async function load(quiet = false) {
  if (timer) clearTimeout(timer)
  if (!id.value || disposed) return
  const request = ++requestId
  if (!quiet) loading.value = true
  try {
    const result = await api.detail(id.value)
    if (request !== requestId || disposed) return
    detail.value = result; error.value = ''
  } catch (cause) { if (request === requestId && !disposed) error.value = cause instanceof Error ? cause.message : '触发详情读取失败' }
  finally { if (request === requestId && !disposed) { loading.value = false; schedule() } }
}
watch(id, () => { requestId++; detail.value = null; error.value = ''; if (timer) clearTimeout(timer); void load() }, { immediate: true })
onUnmounted(() => { disposed = true; requestId++; if (timer) clearTimeout(timer) })
</script>

<template>
  <div class="trigger-trace-detail">
    <YdPageHeader title="群聊触发详情" description="查看本轮实际经过的门槛、模型判断、工具结果和发送回执。"><template #actions><YdButton variant="outline" @click="router.push('/platform/plugins/ai-chatbot/admin/trigger-traces')">返回触发记录</YdButton></template></YdPageHeader>
    <YdPageMain>
      <YdEmpty v-if="!id" title="未选择触发记录" description="请从触发记录列表打开详情。" />
      <YdResult v-else-if="error && !detail" status="error" title="无法读取触发详情" :description="error"><template #extra><YdButton @click="load()">重试</YdButton></template></YdResult>
      <YdLoadingOverlay v-else :loading="loading">
        <div v-if="detail" class="grid min-w-0 gap-6">
          <section class="grid min-w-0 gap-3" aria-label="本轮结果">
            <div class="flex flex-wrap items-center gap-2"><YdTag :variant="outcomeVariant(detail.summary.outcome)">{{ outcomeLabel(detail.summary.outcome) }}</YdTag><span class="text-sm">{{ reasonLabel(detail.summary.reason) }}</span><span v-if="detail.summary.outcome === 'RUNNING'" class="text-xs text-muted-foreground">每 3 秒更新处理进度</span></div>
            <YdAlert v-if="detail.summary.error" variant="destructive" title="本轮错误" :description="detail.summary.error" />
            <YdAlert v-if="error" variant="destructive" title="进度更新失败，保留上次详情" :description="error"><YdButton size="sm" variant="outline" @click="load()">重试</YdButton></YdAlert>
            <YdDescriptions :items="info" :column="2" border />
          </section>
          <section class="grid min-w-0 gap-4" aria-label="处理过程">
            <div><h2 class="font-medium">处理过程</h2><p class="mt-1 text-xs text-muted-foreground">依次展示模型原始建议、机会状态、概率抽样和发送保护。抽样命中后不重新抽样，仅在有新消息时核对草稿是否过时；评分不代表客观准确率。</p></div>
            <YdTimeline v-if="stages.length" :data="stages" compact>
              <template #default="{ item }"><div class="min-w-0"><p class="flex flex-wrap items-baseline gap-2"><strong>{{ item.description }}</strong><time class="text-xs text-muted-foreground">{{ formatDateTime(item.at) }} · +{{ ((Number(item.at) - Number(detail.summary.startedAt)) / 1000).toFixed(1) }} 秒</time></p><YdDescriptions v-if="Object.keys(item.data).length" :items="stageFields(item.data)" :column="1" size="sm" class="mt-2" /></div></template>
            </YdTimeline>
            <YdEmpty v-else title="暂无阶段详情" description="本轮尚未写入阶段信息，或详情存储暂不可用。" />
          </section>
          <section class="grid min-w-0 gap-3 border-t pt-5" aria-label="判断上下文摘要">
            <div><h2 class="font-medium">判断上下文摘要</h2><p class="mt-1 text-xs text-muted-foreground">保留最近一次接话判断或草稿复核时的最多 16 条消息摘要，每条最多 1000 字符；机器人已发送消息会单独标记。这是截断的诊断摘要。</p></div>
            <YdEmpty v-if="!detail.context.length" title="本轮未进入上下文判断" description="请查看上方策略拦截或提前结束的原因。" />
            <article v-for="(item, index) in detail.context" :key="`${item.messageId}-${index}`" class="min-w-0 border-b pb-3">
              <p class="flex flex-wrap items-center gap-2 text-sm"><YdTag variant="secondary">{{ item.role === 'assistant' ? '机器人已发消息' : '群友消息' }}</YdTag><span>{{ item.sender || '未知发言者' }}</span></p><p class="mt-2 whitespace-pre-wrap break-words text-sm">{{ item.content }}</p><p v-if="item.messageId" class="mt-1 break-all text-xs text-muted-foreground">消息 ID：{{ item.messageId }}</p>
            </article>
          </section>
        </div>
      </YdLoadingOverlay>
    </YdPageMain>
  </div>
</template>

<style scoped>
.trigger-trace-detail { min-width: 0; height: 100%; overflow-y: auto; }
</style>
