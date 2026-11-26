<script setup lang="ts">
import { YdButton, YdLoadingOverlay, YdPageHeader, YdPageMain, YdSelect, YdTag } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { OptionsView, RankingEntry } from '../types'
import { computed, onMounted, ref } from 'vue'
import { createMcGuildApi, formatNumber, logoAssetUrl } from '../api/mc-guild-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()

const api = createMcGuildApi(props.sdk)
const loading = ref(false)
const error = ref('')
const sort = ref('level')
const limit = ref(20)
const records = ref<RankingEntry[]>([])
const options = ref<OptionsView | null>(null)

const sortOptions = computed(() => options.value?.sorts ?? [
  { value: 'level', label: '等级' },
  { value: 'members', label: '成员数' },
  { value: 'contribution', label: '贡献' },
  { value: 'created', label: '创建时间' },
])

const limitOptions = [
  { value: 10, label: '前 10 名' },
  { value: 20, label: '前 20 名' },
  { value: 50, label: '前 50 名' },
  { value: 100, label: '前 100 名' },
]

async function load() {
  loading.value = true
  error.value = ''
  try {
    const result = await api.publicApi.rankings({ sort: sort.value, limit: limit.value })
    records.value = result.records
  } catch (e) {
    error.value = e instanceof Error ? e.message : '排行榜加载失败'
  } finally {
    loading.value = false
  }
}

/** 名次对应的排序指标：换排序口径时列上的数字也要跟着换。 */
function metricOf(entry: RankingEntry): string {
  switch (sort.value) {
    case 'members':
      return `${entry.guild.memberCount} 人`
    case 'contribution':
      return formatNumber(entry.guild.contribution)
    case 'created':
      return entry.guild.createdAt ? new Date(Number(entry.guild.createdAt)).toLocaleDateString('zh-CN') : '—'
    default:
      return `Lv.${entry.guild.level}`
  }
}

function onSortChange() {
  void load()
}

onMounted(async () => {
  try {
    options.value = await api.publicApi.options()
  } catch {
    // 选项失败沿用默认口径
  }
  await load()
})
</script>

<template>
  <YdPageHeader
    title="公会排行"
    description="按等级、成员数、贡献或创建时间排序的公会榜单，官网首页与排行榜页共用同一份数据。"
  />

  <YdPageMain>
    <div class="mcg-page">
      <div class="mcg-toolbar">
        <YdSelect v-model="sort" :options="sortOptions" placeholder="排序口径" @change="onSortChange" />
        <YdSelect v-model="limit" :options="limitOptions" placeholder="数量" @change="onSortChange" />
        <div class="mcg-toolbar__actions">
          <YdButton :loading="loading" @click="load">刷新</YdButton>
        </div>
      </div>

      <p v-if="error" class="mcg-hint">{{ error }}</p>

      <YdLoadingOverlay :loading="loading">
        <p v-if="!records.length && !loading" class="mcg-hint">还没有公会数据：请管理员先在「数据同步」拉取或上传一份导出。</p>
        <ol v-else class="flex flex-col gap-2 list-none p-0 m-0">
          <li
            v-for="entry in records"
            :key="entry.guild.id"
            class="mcg-guild-card"
            :style="{ gridTemplateColumns: '48px 56px minmax(0, 1fr) auto' }"
          >
            <span class="mcg-rank" :data-rank="entry.rank <= 3 ? '1' : '0'">{{ entry.rank }}</span>
            <div class="mcg-avatar">
              <img v-if="entry.guild.hasLogo" :src="logoAssetUrl(props.sdk, entry.guild.logoUrl)" :alt="`${entry.guild.name} LOGO`" loading="lazy">
              <span v-else>{{ entry.guild.name.slice(0, 1) }}</span>
            </div>
            <div class="flex flex-col gap-1 min-w-0">
              <h3 class="mcg-title">
                {{ entry.guild.name }}
                <YdTag v-if="entry.guild.tag" size="small" class="ml-1">{{ entry.guild.tag }}</YdTag>
              </h3>
              <p class="mcg-meta">
                {{ entry.guild.memberCount }} 人<template v-if="entry.guild.leaderName"> · 会长 {{ entry.guild.leaderName }}</template>
              </p>
            </div>
            <span class="mcg-title" style="white-space: nowrap">{{ metricOf(entry) }}</span>
          </li>
        </ol>
      </YdLoadingOverlay>
    </div>
  </YdPageMain>
</template>
