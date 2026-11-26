<script setup lang="ts">
import type { PdsCacheSummary } from '../types'
import { YdDescriptions, YdStat, YdStats } from '@yudream/components'
import { computed } from 'vue'
import { formatSize, formatTime } from '../composables/ymcl-protocol'

const props = defineProps<{ summary?: PdsCacheSummary }>()
const downloads = computed(() => [
  { label: '下载请求', value: props.summary?.downloads.requests ?? '—' },
  { label: 'PDS 命中', value: props.summary?.downloads.hits ?? '—' },
  { label: '回源请求', value: props.summary?.downloads.fallbacks ?? '—' },
  { label: '命中率', value: props.summary?.downloads.requests
    ? `${(props.summary.downloads.hits / props.summary.downloads.requests * 100).toFixed(1)}%` : '—' },
])
const since = computed(() => props.summary?.downloads.since && props.summary.downloads.since !== '0'
  ? formatTime(Number(props.summary.downloads.since)) : '本版本启用后')
</script>

<template>
  <div class="space-y-4 pt-1">
    <YdStats>
      <YdStat title="已缓存文件" :value="summary?.objects.counts.ready ?? '—'" description="整合包与代理文件按内容去重" />
      <YdStat title="缓存容量" :value="summary ? summary.objects.readyBytes === 0 ? '0 B' : formatSize(summary.objects.readyBytes) : '—'" description="已完成 PDS 缓存的文件总大小" />
      <YdStat title="文件队列" :value="summary?.objects.queued ?? '—'" :description="summary ? `处理中 ${summary.objects.active} · 自动重试 ${summary.objects.retrying}` : '等待统计'" />
      <YdStat title="资源队列" :value="summary?.resources?.queued ?? '—'" :description="summary?.resources ? `处理中 ${summary.resources.active} · 自动重试 ${summary.resources.retrying}` : '等待统计'" />
    </YdStats>
    <section class="space-y-2 border-t pt-3" aria-label="下载请求统计">
      <YdDescriptions :items="downloads" :column="4" :mobile-column="2" direction="vertical" size="sm" value-class="text-lg font-semibold tabular-nums" />
      <p class="text-xs leading-relaxed text-muted-foreground">自 {{ since }} 累计。请求次数不代表完成下载；实际下行流量请查看 PDS 控制台。</p>
    </section>
  </div>
</template>
