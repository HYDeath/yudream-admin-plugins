<script setup lang="ts">
import type { PollsApi } from '../api/polls-api'
import type { PollDetail, PollSummary } from '../types'
import { YdButton, YdInput, YdPageHeader, YdTag, useYdToast } from '@yudream/components'
import { onMounted, ref, watch } from 'vue'
import { formatTime, fromDateTimeInput, hasEpoch, pollStatusMeta, toDateTimeInput, typeLabel } from '../utils'

const props = defineProps<{ model: { api: PollsApi } }>()
const api = props.model.api
const toast = useYdToast()

const loading = ref(false)
const saving = ref(false)
const keyword = ref('')
const statusFilter = ref('')
const polls = ref<PollSummary[]>([])
const editing = ref<PollDetail | null>(null)
const dialogOpen = ref(false)

const form = ref({
  title: '',
  description: '',
  type: 'single' as 'single' | 'multiple',
  status: 'active' as 'draft' | 'active' | 'closed',
  startAt: '',
  endAt: '',
  allowRevote: false,
  showResultsBeforeEnd: true,
  showVoterNames: false,
  minServerDays: 0,
  maxInactiveDays: 0,
  options: ['', ''],
})

async function load() {
  loading.value = true
  try {
    const page = await api.adminPolls(keyword.value, statusFilter.value, 1, 100)
    polls.value = page.records ?? []
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '投票列表加载失败'))
  }
  finally {
    loading.value = false
  }
}

function openCreate() {
  editing.value = null
  form.value = {
    title: '', description: '', type: 'single', status: 'active',
    startAt: '', endAt: '',
    allowRevote: false, showResultsBeforeEnd: true, showVoterNames: false,
    minServerDays: 0, maxInactiveDays: 0,
    options: ['', ''],
  }
  dialogOpen.value = true
}

async function openEdit(poll: PollSummary) {
  try {
    const detail = await api.adminPoll(poll.id)
    editing.value = detail
    form.value = {
      title: detail.title,
      description: detail.description,
      type: detail.type,
      status: detail.status,
      startAt: toDateTimeInput(detail.startAt),
      endAt: toDateTimeInput(detail.endAt),
      allowRevote: detail.allowRevote,
      showResultsBeforeEnd: detail.showResultsBeforeEnd,
      showVoterNames: detail.showVoterNames,
      minServerDays: detail.minServerDays,
      maxInactiveDays: detail.maxInactiveDays,
      options: detail.options.map(option => option.text),
    }
    dialogOpen.value = true
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '投票详情加载失败'))
  }
}

function addOption() {
  form.value.options = [...form.value.options, '']
}

function removeOption(index: number) {
  if (form.value.options.length <= 2) {
    return
  }
  form.value.options = form.value.options.filter((_, item) => item !== index)
}

async function save() {
  saving.value = true
  const payload = {
    title: form.value.title.trim(),
    description: form.value.description.trim(),
    type: form.value.type,
    status: form.value.status,
    options: form.value.options.map(item => item.trim()).filter(Boolean),
    startAt: fromDateTimeInput(form.value.startAt),
    endAt: fromDateTimeInput(form.value.endAt),
    allowRevote: form.value.allowRevote,
    showResultsBeforeEnd: form.value.showResultsBeforeEnd,
    showVoterNames: form.value.showVoterNames,
    minServerDays: Number(form.value.minServerDays) || 0,
    maxInactiveDays: Number(form.value.maxInactiveDays) || 0,
  }
  try {
    if (editing.value) {
      await api.updatePoll(editing.value.id, payload)
      toast.success('投票已更新')
    }
    else {
      await api.createPoll(payload)
      toast.success('投票已创建')
    }
    dialogOpen.value = false
    await load()
  }
  catch (error) {
    const body = (error as { response?: { data?: { message?: string } } })?.response?.data
    toast.error(body?.message ?? String((error as Error)?.message ?? '保存失败'))
  }
  finally {
    saving.value = false
  }
}

async function closePoll(poll: PollSummary) {
  try {
    await api.closePoll(poll.id)
    toast.success('投票已结束')
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '操作失败'))
  }
}

async function reopenPoll(poll: PollSummary) {
  try {
    await api.reopenPoll(poll.id)
    toast.success('投票已重新开启')
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '操作失败'))
  }
}

async function removePoll(poll: PollSummary) {
  if (!window.confirm(`确认删除「${poll.title}」吗？票根会一起删除且不可恢复。`)) {
    return
  }
  try {
    await api.deletePoll(poll.id)
    toast.success('投票已删除')
    await load()
  }
  catch (error) {
    toast.error(String((error as Error)?.message ?? '删除失败'))
  }
}

watch([keyword, statusFilter], () => {
  void load()
})

onMounted(load)
</script>

<template>
  <div class="p-4 flex flex-col gap-4">
    <YdPageHeader title="投票管理" description="创建与维护官网投票；玩家提案在「提案审核」页处理。">
      <YdButton @click="openCreate">新建投票</YdButton>
    </YdPageHeader>

    <div class="flex flex-wrap items-center gap-2">
      <YdInput v-model="keyword" placeholder="搜索标题或说明" class="max-w-64" />
      <YdButton size="sm" :variant="statusFilter === '' ? 'default' : 'outline'" @click="statusFilter = ''">全部</YdButton>
      <YdButton size="sm" :variant="statusFilter === 'active' ? 'default' : 'outline'" @click="statusFilter = 'active'">进行中</YdButton>
      <YdButton size="sm" :variant="statusFilter === 'closed' ? 'default' : 'outline'" @click="statusFilter = 'closed'">已结束</YdButton>
      <YdButton size="sm" :variant="statusFilter === 'draft' ? 'default' : 'outline'" @click="statusFilter = 'draft'">草稿</YdButton>
    </div>

    <div class="polls-card overflow-x-auto">
      <div v-if="loading" class="polls-empty">加载中…</div>
      <div v-else-if="polls.length === 0" class="polls-empty">暂无投票，点击「新建投票」创建第一个</div>
      <table v-else class="polls-table">
        <thead>
          <tr>
            <th>标题</th>
            <th>类型</th>
            <th>状态</th>
            <th>参与</th>
            <th>截止</th>
            <th>来源</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="poll in polls" :key="poll.id">
            <td>{{ poll.title }}</td>
            <td>{{ typeLabel(poll.type) }}</td>
            <td>
              <YdTag :variant="pollStatusMeta(poll.status).variant">{{ pollStatusMeta(poll.status).label }}</YdTag>
            </td>
            <td>{{ poll.participantCount }} 人 / {{ poll.totalVotes }} 票</td>
            <td>{{ hasEpoch(poll.endAt) ? formatTime(poll.endAt) : '不限' }}</td>
            <td>{{ poll.sourceLabel || (poll.source === 'player' ? '玩家投票' : '官方') }}</td>
            <td class="flex flex-wrap gap-1">
              <YdButton size="sm" variant="ghost" @click="openEdit(poll)">编辑</YdButton>
              <YdButton v-if="poll.status !== 'closed'" size="sm" variant="ghost" @click="closePoll(poll)">结束</YdButton>
              <YdButton v-else size="sm" variant="ghost" @click="reopenPoll(poll)">重开</YdButton>
              <YdButton size="sm" variant="ghost" @click="removePoll(poll)">删除</YdButton>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="dialogOpen" class="fixed inset-0 z-50 flex items-start justify-center overflow-auto bg-black/40 p-6" @click.self="dialogOpen = false">
      <div class="polls-card w-full max-w-3xl">
        <div class="mb-3 flex items-center justify-between">
          <span class="polls-card-title">{{ editing ? '编辑投票' : '新建投票' }}</span>
          <YdButton size="sm" variant="ghost" @click="dialogOpen = false">关闭</YdButton>
        </div>
        <div class="polls-form">
          <div class="polls-form-row">
            <span class="polls-form-label">标题</span>
            <div class="polls-form-control"><YdInput v-model="form.title" /></div>
          </div>
          <div class="polls-form-row">
            <span class="polls-form-label">说明</span>
            <div class="polls-form-control"><YdInput v-model="form.description" type="textarea" :rows="3" /></div>
          </div>
          <div class="polls-form-row">
            <span class="polls-form-label">类型 / 状态</span>
            <div class="polls-form-control flex gap-2">
              <YdButton size="sm" :variant="form.type === 'single' ? 'default' : 'outline'" @click="form.type = 'single'">单选</YdButton>
              <YdButton size="sm" :variant="form.type === 'multiple' ? 'default' : 'outline'" @click="form.type = 'multiple'">多选</YdButton>
              <YdButton size="sm" :variant="form.status === 'active' ? 'default' : 'outline'" @click="form.status = 'active'">进行中</YdButton>
              <YdButton size="sm" :variant="form.status === 'draft' ? 'default' : 'outline'" @click="form.status = 'draft'">草稿</YdButton>
              <YdButton size="sm" :variant="form.status === 'closed' ? 'default' : 'outline'" @click="form.status = 'closed'">已结束</YdButton>
            </div>
          </div>
          <div class="polls-form-row">
            <span class="polls-form-label">起止时间</span>
            <div class="polls-form-control flex flex-wrap gap-2">
              <input v-model="form.startAt" type="datetime-local" class="rounded-md border px-3 py-2 text-sm">
              <input v-model="form.endAt" type="datetime-local" class="rounded-md border px-3 py-2 text-sm">
              <span class="polls-muted">留空表示立即开始 / 不限结束</span>
            </div>
          </div>
          <div class="polls-form-row">
            <span class="polls-form-label">选项</span>
            <div class="polls-form-control flex flex-col gap-2">
              <div v-for="(_, index) in form.options" :key="index" class="polls-option-row">
                <YdInput v-model="form.options[index]" :placeholder="`选项 ${index + 1}`" />
                <YdButton size="sm" variant="ghost" :disabled="form.options.length <= 2" @click="removeOption(index)">删除</YdButton>
              </div>
              <div><YdButton size="sm" variant="outline" @click="addOption">添加选项</YdButton></div>
              <p v-if="editing && Number(editing.participantCount) > 0" class="polls-muted">
                该投票已有票根：选项只能按原顺序改文字，不能增删。
              </p>
            </div>
          </div>
          <div class="polls-form-row">
            <span class="polls-form-label">参与规则</span>
            <div class="polls-form-control flex flex-wrap items-center gap-4">
              <label class="flex items-center gap-2 text-sm"><input v-model="form.allowRevote" type="checkbox">允许改票</label>
              <label class="flex items-center gap-2 text-sm"><input v-model="form.showResultsBeforeEnd" type="checkbox">提前公开结果</label>
              <label class="flex items-center gap-2 text-sm"><input v-model="form.showVoterNames" type="checkbox">公开投票人</label>
              <label class="flex items-center gap-2 text-sm">
                进服满
                <input v-model.number="form.minServerDays" type="number" min="0" class="w-20 rounded-md border px-2 py-1">
                天
              </label>
              <label class="flex items-center gap-2 text-sm">
                最近
                <input v-model.number="form.maxInactiveDays" type="number" min="0" class="w-20 rounded-md border px-2 py-1">
                天内活跃
              </label>
            </div>
          </div>
          <div class="flex justify-end gap-2">
            <YdButton variant="ghost" @click="dialogOpen = false">取消</YdButton>
            <YdButton :loading="saving" @click="save">保存</YdButton>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
