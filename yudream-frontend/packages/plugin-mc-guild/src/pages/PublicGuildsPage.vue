<script setup lang="ts">
import { YdInput, YdLoadingOverlay, YdPagination, YdSelect, YdTag } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { GuildSummary, OptionsView } from '../types'
import { computed, onMounted, ref } from 'vue'
import { createMcGuildApi, formatNumber, logoAssetUrl } from '../api/mc-guild-api'

/**
 * 官网公开页（/guilds）：匿名可访问，渲染在站点外壳内。
 * 不引用任何管理端组件或数据，全部来自 /public/**。
 */
const props = defineProps<{ sdk: YuDreamPluginSdk }>()

const api = createMcGuildApi(props.sdk)
const loading = ref(false)
const error = ref('')
const keyword = ref('')
const sort = ref('level')
const page = ref(1)
const size = ref(24)
const total = ref(0)
const records = ref<GuildSummary[]>([])
const options = ref<OptionsView | null>(null)
const title = ref('服务器公会')

const sortOptions = computed(() => options.value?.sorts ?? [
  { value: 'level', label: '等级' },
  { value: 'members', label: '成员数' },
  { value: 'contribution', label: '贡献' },
  { value: 'created', label: '创建时间' },
])

async function load() {
  loading.value = true
  error.value = ''
  try {
    const result = await api.publicApi.guilds({
      keyword: keyword.value.trim(),
      sort: sort.value,
      page: page.value,
      size: size.value,
    })
    records.value = result.records
    total.value = result.total
  } catch (e) {
    error.value = e instanceof Error ? e.message : '公会数据加载失败'
  } finally {
    loading.value = false
  }
}

function onSearch() {
  page.value = 1
  void load()
}

function onPageChange(value: number) {
  page.value = value
  void load()
}

onMounted(async () => {
  try {
    const meta = await api.publicApi.meta()
    title.value = meta.title
    sort.value = meta.defaultSort
  } catch {
    // 元信息失败沿用默认标题
  }
  await load()
})
</script>

<template>
  <div class="mcg-public">
    <header class="mcg-public__header">
      <h1 class="mcg-public__title">{{ title }}</h1>
      <p class="mcg-public__desc">等级、成员与贡献一目了然；点开公会查看会长、标语与完整成员名单。</p>
    </header>

    <div class="mcg-toolbar">
      <YdInput v-model="keyword" allow-clear placeholder="搜索公会名、标签或会长" @press-enter="onSearch" />
      <YdSelect v-model="sort" :options="sortOptions" placeholder="排序" @change="onSearch" />
    </div>

    <p v-if="error" class="mcg-hint">{{ error }}</p>

    <YdLoadingOverlay :loading="loading">
      <p v-if="!records.length && !loading" class="mcg-hint">还没有公会数据。</p>
      <div v-else class="mcg-grid">
        <article v-for="guild in records" :key="guild.id" class="mcg-guild-card">
          <div class="mcg-avatar">
            <img v-if="guild.hasLogo" :src="logoAssetUrl(props.sdk, guild.logoUrl)" :alt="`${guild.name} LOGO`" loading="lazy">
            <span v-else>{{ guild.name.slice(0, 1) }}</span>
          </div>
          <div class="flex flex-col gap-1 min-w-0">
            <h2 class="mcg-title">
              {{ guild.name }}
              <YdTag v-if="guild.tag" size="small" class="ml-1">{{ guild.tag }}</YdTag>
            </h2>
            <p class="mcg-meta">
              Lv.{{ guild.level }} · {{ guild.memberCount }} 人<template v-if="guild.leaderName"> · 会长 {{ guild.leaderName }}</template>
            </p>
            <p v-if="guild.slogan" class="mcg-slogan">{{ guild.slogan }}</p>
            <p class="mcg-meta">贡献 {{ formatNumber(guild.contribution) }}</p>
          </div>
        </article>
      </div>
    </YdLoadingOverlay>

    <YdPagination v-model:page="page" v-model:size="size" :total="total" @page-change="onPageChange" @size-change="onSearch" />
  </div>
</template>

<style scoped>
.mcg-public {
  max-width: 1120px;
  margin: 0 auto;
  padding: 24px 16px 48px;
  display: grid;
  gap: 16px;
}

.mcg-public__header {
  display: grid;
  gap: 6px;
}

.mcg-public__title {
  margin: 0;
  font-size: 26px;
  font-weight: 800;
  color: var(--color-text-1);
}

.mcg-public__desc {
  margin: 0;
  font-size: 13px;
  color: var(--color-text-3);
}
</style>
