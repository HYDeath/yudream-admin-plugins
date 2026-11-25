<script setup lang="ts">
import type { PollsApi } from '../api/polls-api'
import type { ProposalView } from '../types'
import { YdButton, YdInput, YdPageHeader, YdTag, useYdToast } from '@yudream/components'
import { onMounted, ref } from 'vue'
import { formatTime, hasEpoch, proposalStatusMeta, typeLabel } from '../utils'

const props = defineProps<{ model: { api: PollsApi } }>()
const api = props.model.api
const toast = useYdToast()

const loading = ref(false)
const statusFilter = ref('pending')
const keyword = ref('')
const proposals = ref<ProposalView[]>([])
const approving = ref<Record<string, number>>({})
const rejectReason = ref<Record<string, string>>({})

async function load() {
  loading.value = true
  try {
    const page = await api.adminProposals(statusFilter.value, keyword.value, 1, 100)
    proposals.value = page.records ?? []
    for (const proposal of proposals.value) {
      if (approving.value[proposal.id] === undefined) {
        approving.value[proposal.id] = 7
      }
    }
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '提案列表加载失败'))
  }
  finally {
    loading.value = false
  }
}

async function approve(proposal: ProposalView) {
  try {
    await api.approveProposal(proposal.id, Number(approving.value[proposal.id]) || 7)
    toast.success('已通过，投票已创建')
    await load()
  }
  catch (error) {
    const body = (error as { response?: { data?: { message?: string } } })?.response?.data
    toast.error(body?.message ?? String((error as Error)?.message ?? '审核失败'))
  }
}

async function reject(proposal: ProposalView) {
  try {
    await api.rejectProposal(proposal.id, rejectReason.value[proposal.id] ?? '')
    toast.success('已驳回')
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '驳回失败'))
  }
}

onMounted(load)
</script>

<template>
  <div class="p-4 flex flex-col gap-4">
    <YdPageHeader title="提案审核" description="玩家发起投票需要在此审核；通过后按设定时长自动生成正式投票。" />

    <div class="flex flex-wrap items-center gap-2">
      <YdInput v-model="keyword" placeholder="搜索标题或申请人" class="max-w-64" @change="load" />
      <YdButton v-for="item in [{ value: 'pending', label: '待审核' }, { value: 'approved', label: '已通过' }, { value: 'rejected', label: '已驳回' }, { value: 'all', label: '全部' }]"
                :key="item.value"
                size="sm"
                :variant="statusFilter === item.value ? 'default' : 'outline'"
                @click="statusFilter = item.value; load()">
        {{ item.label }}
      </YdButton>
    </div>

    <div v-if="loading" class="polls-card polls-empty">加载中…</div>
    <div v-else-if="proposals.length === 0" class="polls-card polls-empty">没有符合条件的提案</div>
    <div v-else class="flex flex-col gap-3">
      <div v-for="proposal in proposals" :key="proposal.id" class="polls-card">
        <div class="flex items-start justify-between gap-3">
          <div>
            <span class="polls-card-title">{{ proposal.title }}</span>
            <p class="polls-card-desc">{{ proposal.description }}</p>
          </div>
          <YdTag :variant="proposalStatusMeta(proposal.status).variant">
            {{ proposalStatusMeta(proposal.status).label }}
          </YdTag>
        </div>
        <div class="polls-meta">
          <YdTag variant="outline">{{ typeLabel(proposal.type) }}</YdTag>
          <span>申请人：{{ proposal.proposerLabel || proposal.proposerId }}</span>
          <span>提交于 {{ formatTime(proposal.createdAt) }}</span>
          <span v-if="hasEpoch(proposal.reviewedAt)">审核于 {{ formatTime(proposal.reviewedAt) }}</span>
        </div>
        <ol class="mt-3 list-decimal pl-5 text-sm">
          <li v-for="(option, index) in proposal.options" :key="index">{{ option }}</li>
        </ol>
        <p v-if="proposal.rejectReason" class="polls-muted mt-2">驳回原因：{{ proposal.rejectReason }}</p>

        <div v-if="proposal.status === 'pending'" class="mt-4 flex flex-wrap items-center gap-2">
          <label class="flex items-center gap-2 text-sm">
            投票时长
            <input v-model.number="approving[proposal.id]" type="number" min="1" max="90" class="w-20 rounded-md border px-2 py-1">
            天
          </label>
          <YdButton size="sm" @click="approve(proposal)">通过并创建投票</YdButton>
          <YdInput v-model="rejectReason[proposal.id]" placeholder="驳回原因（可选）" class="max-w-64" />
          <YdButton size="sm" variant="ghost" @click="reject(proposal)">驳回</YdButton>
        </div>
      </div>
    </div>
  </div>
</template>
