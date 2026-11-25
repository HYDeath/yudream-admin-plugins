<script setup lang="ts">
import type { PollsApi } from '../api/polls-api'
import type { PollMeta, ProposalView } from '../types'
import { YdButton, YdInput, YdPageHeader, YdTag, useYdToast } from '@yudream/components'
import { computed, onMounted, ref } from 'vue'
import { formatTime, proposalStatusMeta, typeLabel } from '../utils'

const props = defineProps<{ model: { api: PollsApi } }>()
const api = props.model.api
const toast = useYdToast()

const loading = ref(false)
const submitting = ref(false)
const meta = ref<PollMeta | null>(null)
const title = ref('')
const description = ref('')
const type = ref<'single' | 'multiple'>('single')
const options = ref<string[]>(['', ''])
const proposals = ref<ProposalView[]>([])

/** 开关与上限全部来自后端设置，前端不再硬编码。 */
const enabled = computed(() => meta.value?.proposalsEnabled === true)
const maxOptions = computed(() => meta.value?.proposalMaxOptions ?? 12)
const ruleHint = computed(() => {
  if (!meta.value) {
    return ''
  }
  const parts: string[] = []
  if (meta.value.proposalMinRegisterDays > 0) {
    parts.push(`注册需满 ${meta.value.proposalMinRegisterDays} 天`)
  }
  if (meta.value.proposalRequireTodayLogin) {
    parts.push('当天需登录过服务器')
  }
  if (meta.value.proposalMaxPending > 0) {
    parts.push(`待审核申请上限 ${meta.value.proposalMaxPending} 个`)
  }
  return parts.join('，')
})

async function load() {
  loading.value = true
  try {
    const [loadedMeta, loadedProposals] = await Promise.all([
      api.meta(),
      api.myProposals(),
    ])
    meta.value = loadedMeta
    proposals.value = loadedProposals
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '我的申请加载失败'))
  }
  finally {
    loading.value = false
  }
}

function addOption() {
  if (options.value.length >= maxOptions.value) {
    toast.warning(`最多 ${maxOptions.value} 个选项`)
    return
  }
  options.value = [...options.value, '']
}

function removeOption(index: number) {
  if (options.value.length <= 2) {
    return
  }
  options.value = options.value.filter((_, item) => item !== index)
}

async function submit() {
  submitting.value = true
  try {
    const response = await api.submitProposal({
      title: title.value.trim(),
      description: description.value.trim(),
      type: type.value,
      options: options.value.map(item => item.trim()).filter(Boolean),
    })
    toast.success(response.message || '投票申请已提交')
    title.value = ''
    description.value = ''
    options.value = ['', '']
    await load()
  }
  catch (error) {
    const body = (error as { response?: { data?: { message?: string } } })?.response?.data
    toast.error(body?.message ?? String((error as Error)?.message ?? '提交失败'))
  }
  finally {
    submitting.value = false
  }
}

async function withdraw(proposal: ProposalView) {
  try {
    await api.withdrawProposal(proposal.id)
    toast.success('已撤回申请')
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '撤回失败'))
  }
}

onMounted(load)
</script>

<template>
  <div class="p-4 flex flex-col gap-4">
    <YdPageHeader title="发起投票" description="提交后由管理员审核，通过后自动生成正式投票；审核周期与资格要求由管理员在设置中配置。" />

    <div v-if="!enabled" class="polls-card polls-muted">当前未开放玩家发起投票，请联系管理员。</div>

    <div v-else class="polls-card polls-form">
      <div class="polls-form-row">
        <span class="polls-form-label">投票标题</span>
        <div class="polls-form-control">
          <YdInput v-model="title" placeholder="例如：下个赛季的服务器玩法方向" />
        </div>
      </div>
      <div class="polls-form-row">
        <span class="polls-form-label">投票说明</span>
        <div class="polls-form-control">
          <YdInput v-model="description" type="textarea" :rows="4" placeholder="说明投票背景、范围与预期结果" />
        </div>
      </div>
      <div class="polls-form-row">
        <span class="polls-form-label">投票类型</span>
        <div class="polls-form-control flex gap-2">
          <YdButton size="sm" :variant="type === 'single' ? 'default' : 'outline'" @click="type = 'single'">单选</YdButton>
          <YdButton size="sm" :variant="type === 'multiple' ? 'default' : 'outline'" @click="type = 'multiple'">多选</YdButton>
        </div>
      </div>
      <div class="polls-form-row">
        <span class="polls-form-label">投票选项</span>
        <div class="polls-form-control flex flex-col gap-2">
          <div v-for="(_, index) in options" :key="index" class="polls-option-row">
            <YdInput v-model="options[index]" :placeholder="`选项 ${index + 1}`" />
            <YdButton size="sm" variant="ghost" :disabled="options.length <= 2" @click="removeOption(index)">删除</YdButton>
          </div>
          <div>
            <YdButton size="sm" variant="outline" @click="addOption">添加选项</YdButton>
          </div>
          <p class="polls-muted">
            最多 {{ maxOptions }} 个选项，标题最多 {{ meta?.proposalMaxTitleLength ?? 80 }} 字、说明最多 {{ meta?.proposalMaxDescriptionLength ?? 800 }} 字。
          </p>
          <p v-if="ruleHint" class="polls-muted">参与条件：{{ ruleHint }}</p>
        </div>
      </div>
      <div class="flex justify-end">
        <YdButton :loading="submitting" @click="submit">提交申请</YdButton>
      </div>
    </div>

    <div class="polls-card">
      <div class="polls-card-title mb-3">我的申请</div>
      <div v-if="loading" class="polls-empty">加载中…</div>
      <div v-else-if="proposals.length === 0" class="polls-empty">还没有提交过投票申请</div>
      <div v-else class="flex flex-col gap-2">
        <div v-for="proposal in proposals" :key="proposal.id" class="rounded-md border p-3">
          <div class="flex items-start justify-between gap-3">
            <span class="polls-card-title">{{ proposal.title }}</span>
            <YdTag :variant="proposalStatusMeta(proposal.status).variant">
              {{ proposalStatusMeta(proposal.status).label }}
            </YdTag>
          </div>
          <p v-if="proposal.description" class="polls-card-desc">{{ proposal.description }}</p>
          <div class="polls-meta">
            <YdTag variant="outline">{{ typeLabel(proposal.type) }}</YdTag>
            <span>{{ proposal.options.length }} 个选项</span>
            <span>提交于 {{ formatTime(proposal.createdAt) }}</span>
            <span v-if="proposal.rejectReason">原因：{{ proposal.rejectReason }}</span>
          </div>
          <div v-if="proposal.status === 'pending'" class="mt-2">
            <YdButton size="sm" variant="ghost" @click="withdraw(proposal)">撤回申请</YdButton>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
