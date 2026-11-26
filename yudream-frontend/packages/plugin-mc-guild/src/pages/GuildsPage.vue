<script setup lang="ts">
import { YdButton, YdDrawer, YdInput, YdLoadingOverlay, YdPageHeader, YdPageMain, YdPagination, YdResponsiveEnhancedTable, YdSelect, YdTag } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { TableColumn } from '@yudream/components'
import type { GuildDetail, GuildMemberView, GuildSummary, OptionsView } from '../types'
import { computed, onMounted, ref } from 'vue'
import { createMcGuildApi, formatNumber, formatTime, logoAssetUrl } from '../api/mc-guild-api'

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

const detailOpen = ref(false)
const detailLoading = ref(false)
const detail = ref<GuildDetail | null>(null)

const sortOptions = computed(() => options.value?.sorts ?? [
  { value: 'level', label: '等级' },
  { value: 'members', label: '成员数' },
  { value: 'contribution', label: '贡献' },
  { value: 'created', label: '创建时间' },
])

const memberColumns: TableColumn<GuildMemberView>[] = [
  { accessorKey: 'name', header: '玩家', width: 200 },
  { id: 'role', header: '职位', width: 120 },
  { id: 'rank', header: '游戏内 rank', width: 160 },
  { id: 'contribution', header: '贡献', width: 120 },
  { id: 'joinedAt', header: '加入时间', width: 180 },
]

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
    error.value = e instanceof Error ? e.message : '公会列表加载失败'
  } finally {
    loading.value = false
  }
}

async function openDetail(guild: GuildSummary) {
  detailOpen.value = true
  detailLoading.value = true
  detail.value = null
  try {
    detail.value = await api.publicApi.guild(guild.id)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '公会详情加载失败'
    detailOpen.value = false
  } finally {
    detailLoading.value = false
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
    options.value = await api.publicApi.options()
    sort.value = options.value.defaultSort
  } catch {
    // 选项加载失败时沿用默认排序，不阻断列表
  }
  await load()
})
</script>

<template>
  <YdPageHeader
    title="公会总览"
    description="来自 PlayerGuild 的公会数据快照：按等级、成员数或贡献排序，点开查看成员、会长与标语。"
  />

  <YdPageMain>
    <div class="mcg-page">
      <div class="mcg-toolbar">
        <YdInput
          v-model="keyword"
          allow-clear
          placeholder="搜索公会名、标签或会长"
          @press-enter="onSearch"
        />
        <YdSelect v-model="sort" :options="sortOptions" placeholder="排序" @change="onSearch" />
        <div class="mcg-toolbar__actions">
          <YdButton type="primary" @click="onSearch">搜索</YdButton>
          <YdButton :loading="loading" @click="load">刷新</YdButton>
        </div>
      </div>

      <p v-if="error" class="mcg-hint">{{ error }}</p>

      <YdLoadingOverlay :loading="loading">
        <div v-if="!records.length && !loading" class="mcg-hint">还没有公会数据：请管理员先在「数据同步」拉取或上传一份导出。</div>
        <div v-else class="mcg-grid">
          <article
            v-for="guild in records"
            :key="guild.id"
            class="mcg-guild-card"
            role="button"
            tabindex="0"
            @click="openDetail(guild)"
            @keydown.enter.prevent="openDetail(guild)"
            @keydown.space.prevent="openDetail(guild)"
          >
            <div class="mcg-avatar">
              <img v-if="guild.hasLogo" :src="logoAssetUrl(props.sdk, guild.logoUrl)" :alt="`${guild.name} LOGO`" loading="lazy">
              <span v-else>{{ guild.name.slice(0, 1) }}</span>
            </div>
            <div class="flex flex-col gap-1 min-w-0">
              <h3 class="mcg-title">
                {{ guild.name }}
                <YdTag v-if="guild.tag" size="small" class="ml-1">{{ guild.tag }}</YdTag>
              </h3>
              <p class="mcg-meta">
                Lv.{{ guild.level }} · {{ guild.memberCount }} 人<template v-if="guild.leaderName"> · 会长 {{ guild.leaderName }}</template>
              </p>
              <p v-if="guild.slogan" class="mcg-meta">{{ guild.slogan }}</p>
            </div>
          </article>
        </div>
      </YdLoadingOverlay>

      <YdPagination
        v-model:page="page"
        v-model:size="size"
        :total="total"
        @page-change="onPageChange"
        @size-change="onSearch"
      />
    </div>
  </YdPageMain>

  <YdDrawer v-model:visible="detailOpen" :width="720" title="公会详情" :footer="false">
    <YdLoadingOverlay :loading="detailLoading">
      <div v-if="detail" class="flex flex-col gap-4">
        <div class="mcg-profile">
          <div class="flex items-center gap-3 min-w-0">
            <div class="mcg-avatar mcg-avatar--lg">
              <img v-if="detail.guild.hasLogo" :src="logoAssetUrl(props.sdk, detail.guild.logoUrl)" :alt="`${detail.guild.name} LOGO`">
              <span v-else>{{ detail.guild.name.slice(0, 1) }}</span>
            </div>
            <div class="min-w-0">
              <h3 class="mcg-title">{{ detail.guild.name }}</h3>
              <p class="mcg-meta">{{ detail.guild.tag || '无标签' }} · Lv.{{ detail.guild.level }}</p>
              <p class="mcg-meta">会长：{{ detail.guild.leaderName || '—' }}</p>
            </div>
          </div>
        </div>

        <div>
          <p class="mcg-slogan">{{ detail.guild.slogan || '这个公会还没有标语。' }}</p>
          <p class="mcg-hint">
            经验 {{ formatNumber(detail.guild.experience) }} · 贡献 {{ formatNumber(detail.guild.contribution) }}
            · 成员 {{ detail.guild.memberCount }} · 创建于 {{ formatTime(detail.guild.createdAt) }}
          </p>
        </div>

        <div class="mcg-section">
          <h4 class="mcg-section-title">成员</h4>
          <YdResponsiveEnhancedTable
            row-key="uuid"
            table-root-class="rounded-lg overflow-hidden"
            table-class="min-w-[720px]"
            border
            stripe
            :columns="memberColumns"
            :data="detail.members"
            empty-text="这个公会还没有成员数据。"
          >
            <template #cell-role="{ row }">
              <YdTag :color="row.original.role === 'LEADER' ? 'gold' : row.original.role === 'OFFICER' ? 'arcoblue' : 'gray'">
                {{ row.original.roleLabel }}
              </YdTag>
            </template>
            <template #cell-contribution="{ row }">{{ formatNumber(row.original.contribution) }}</template>
            <template #cell-joinedAt="{ row }">{{ formatTime(row.original.joinedAt) }}</template>
          </YdResponsiveEnhancedTable>
        </div>
      </div>
      <p v-else-if="!detailLoading" class="mcg-hint">未加载到公会详情。</p>
    </YdLoadingOverlay>
  </YdDrawer>
</template>
