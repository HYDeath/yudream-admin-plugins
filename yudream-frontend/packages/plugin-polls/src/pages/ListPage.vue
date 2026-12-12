<script setup lang="ts">
import type { PollsApi } from '../api/polls-api'
import type { EligibilityView, PollDetail, PollResults, PollSummary } from '../types'
import { YdAction, YdButton, YdPageHeader, YdTag, useYdToast } from '@yudream/components'
import { computed, onMounted, ref } from 'vue'
import { formatTime, hasEpoch, percentageForVotes, pollStatusMeta, typeLabel } from '../utils'

const props = defineProps<{ model: { api: PollsApi } }>()
const api = props.model.api
const toast = useYdToast()

const loading = ref(false)
const polls = ref<PollSummary[]>([])
const activeId = ref('')
const detail = ref<PollDetail | null>(null)
const eligibility = ref<EligibilityView | null>(null)
const results = ref<PollResults | null>(null)
const selected = ref<string[]>([])
const submitting = ref(false)

const active = computed(() => detail.value)

async function load() {
  loading.value = true
  try {
    polls.value = await api.myPolls()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '投票列表加载失败'))
  }
  finally {
    loading.value = false
  }
}

async function open(poll: PollSummary) {
  activeId.value = poll.id
  detail.value = null
  results.value = null
  eligibility.value = null
  selected.value = []
  try {
    const [loadedDetail, loadedEligibility] = await Promise.all([
      api.poll(poll.id),
      api.eligibility(poll.id),
    ])
    detail.value = loadedDetail
    eligibility.value = loadedEligibility
    selected.value = [...(loadedDetail.myOptionIds ?? [])]
    if (!loadedDetail.accepting || loadedDetail.showResultsBeforeEnd) {
      results.value = await api.results(poll.id).catch(() => null)
    }
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '投票详情加载失败'))
  }
}

function toggle(optionId: string) {
  if (!detail.value || detail.value.type === 'single') {
    selected.value = [optionId]
    return
  }
  selected.value = selected.value.includes(optionId)
    ? selected.value.filter(item => item !== optionId)
    : [...selected.value, optionId]
}

async function submit() {
  if (!detail.value) {
    return
  }
  if (selected.value.length === 0) {
    toast.warning('请先选择投票选项')
    return
  }
  submitting.value = true
  try {
    const response = await api.vote(detail.value.id, selected.value)
    toast.success(response.message || '投票成功')
    await open(detail.value)
    await load()
  }
  catch (error) {
    const body = (error as { response?: { data?: { message?: string } } })?.response?.data
    toast.error(body?.message ?? String((error as Error)?.message ?? '投票提交失败'))
  }
  finally {
    submitting.value = false
  }
}

function percent(optionId: string) {
  const item = results.value?.results.find(result => result.optionId === optionId)
  if (item) {
    return item.percentage
  }
  const options = detail.value?.options ?? []
  const counts = options.map(option => Number(option.voteCount))
  if (!counts.length || counts.some(count => !Number.isFinite(count) || count < 0)) {
    return '0.00'
  }
  const total = counts.reduce((sum, count) => sum + count, 0)
  const count = Number(options.find(option => option.id === optionId)?.voteCount ?? 0)
  return percentageForVotes(count, total)
}

onMounted(load)
</script>

<template>
  <div class="p-4 flex flex-col gap-4">
    <YdPageHeader title="投票" description="官网与玩家提案发起的投票都在这里参与；点击卡片查看详情与结果。" />

    <div v-if="loading" class="polls-empty">加载中…</div>
    <div v-else-if="polls.length === 0" class="polls-empty">暂无进行中的投票</div>
    <div v-else class="grid gap-3 md:grid-cols-2">
      <YdAction v-for="poll in polls" :key="poll.id" class="polls-card cursor-pointer" @click="open(poll)">
        <div class="flex items-start justify-between gap-3">
          <span class="polls-card-title">{{ poll.title }}</span>
          <YdTag :variant="pollStatusMeta(poll.status).variant">{{ pollStatusMeta(poll.status).label }}</YdTag>
        </div>
        <p v-if="poll.description" class="polls-card-desc line-clamp-2">{{ poll.description }}</p>
        <div class="polls-meta">
          <YdTag variant="outline">{{ typeLabel(poll.type) }}</YdTag>
          <span v-if="poll.sourceLabel">{{ poll.sourceLabel }}</span>
          <span>{{ poll.optionCount }} 个选项</span>
          <span>{{ poll.participantCount }} 人参与</span>
          <span v-if="hasEpoch(poll.endAt)">截止 {{ formatTime(poll.endAt) }}</span>
        </div>
      </YdAction>
    </div>

    <div v-if="activeId" class="polls-card">
      <div v-if="!active" class="polls-empty">加载详情…</div>
      <template v-else>
        <div class="flex items-start justify-between gap-3">
          <div>
            <div class="polls-card-title">{{ active.title }}</div>
            <p v-if="active.description" class="polls-card-desc">{{ active.description }}</p>
          </div>
          <YdButton size="sm" variant="ghost" @click="activeId = ''">收起</YdButton>
        </div>

        <div class="polls-meta">
          <YdTag variant="outline">{{ typeLabel(active.type) }}</YdTag>
          <span v-if="active.allowRevote">允许改票</span>
          <span v-if="active.minServerDays">需进服满 {{ active.minServerDays }} 天</span>
          <span v-if="active.maxInactiveDays">需 {{ active.maxInactiveDays }} 天内活跃</span>
          <span v-if="!active.accepting">投票已结束</span>
        </div>

        <div class="mt-4 flex flex-col gap-2">
          <YdAction
            v-for="option in active.options"
            :key="option.id"
            type="button"
            class="polls-option-row w-full rounded-md border p-3 text-left"
            :class="selected.includes(option.id) ? 'border-[var(--polls-accent)]' : ''"
            :disabled="!active.accepting"
            @click="toggle(option.id)"
          >
            <span class="flex-1">{{ option.text }}</span>
            <span v-if="Number(option.voteCount) >= 0" class="polls-muted">{{ option.voteCount }} 票 / {{ percent(option.id) }}%</span>
            <YdTag v-if="selected.includes(option.id)" variant="default">已选</YdTag>
          </YdAction>
        </div>

        <div class="mt-4 flex items-center gap-3">
          <YdButton
            v-if="active.accepting"
            :loading="submitting"
            :disabled="!eligibility?.eligible"
            @click="submit"
          >
            {{ selected.length > 0 && (active.myOptionIds?.length ?? 0) > 0 && active.allowRevote ? '修改投票' : '提交投票' }}
          </YdButton>
          <span v-if="eligibility && !eligibility.eligible" class="polls-muted">{{ eligibility.reason }}</span>
          <span v-else-if="eligibility?.hasVoted" class="polls-muted">你已经投过票</span>
        </div>

        <div v-if="results" class="mt-5">
          <div class="polls-muted mb-2">共 {{ results.totalVotes }} 票 / {{ results.participantCount }} 人参与</div>
          <div v-for="item in results.results" :key="item.optionId" class="mb-2">
            <div class="flex items-center justify-between text-sm">
              <span>{{ item.optionText }}</span>
              <span class="polls-muted">{{ item.voteCount }} 票 · {{ item.percentage }}%</span>
            </div>
            <div class="polls-bar mt-1">
              <div class="polls-bar-inner" :style="{ width: `${item.percentage}%` }" />
            </div>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>
