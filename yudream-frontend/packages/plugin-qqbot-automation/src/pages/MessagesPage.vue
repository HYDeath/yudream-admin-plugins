<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdFilterSelect, YdInput, YdListToolbar, YdLoadingOverlay, YdPagination, YdResponsiveTable, YdTablePageLayout, type TableColumn } from '@yudream/components'
import { useCommunityScope } from '../composables/useCommunityScope'
import type { ArchivedMember, ArchivedMessage } from '../types'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const { api, connectionId, channelId, connectionOptions, groupOptions, scopeError, retryScope } = useCommunityScope(props.sdk)
const keyword = ref(''), messageId = ref(''), senderId = ref(''), mentionedUserId = ref(''), category = ref(''), recalled = ref('')
const page = ref(1), size = ref(10), total = ref(0)
const rows = ref<ArchivedMessage[]>([]), members = ref<ArchivedMember[]>([])
const loading = ref(false), error = ref('')
const categories = [{ label: '全部分类', value: '' }, { label: '文本', value: 'text' }, { label: '图片/表情', value: 'image' }, { label: '链接', value: 'link' }, { label: '其他', value: 'other' }]
const recalledStates = [{ label: '全部状态', value: '' }, { label: '已撤回', value: 'TRUE' }, { label: '未撤回', value: 'FALSE' }]
const categoryLabel: Record<string, string> = { text: '文本', image: '图片/表情', link: '链接', other: '其他' }
let generation = 0, membersGeneration = 0
onScopeDispose(() => { generation++; membersGeneration++ })
function memberLabel(member: ArchivedMember) { return member.messageCount > 0 ? member.name + '（' + member.id + '）· ' + member.messageCount + ' 条' : member.name }
const memberOptions = computed(() => [{ label: '不限成员', value: '' }, ...members.value.map(m => ({ label: memberLabel(m), value: m.id }))])
const columns: TableColumn<ArchivedMessage>[] = [
  { id: 'senderName', accessorKey: 'senderName', header: '发送者', width: 180 },
  { id: 'content', header: '消息正文' },
  { id: 'category', header: '分类', width: 110 },
  { id: 'recalled', header: '撤回', width: 90 },
  { id: 'receivedAt', header: '接收时间', width: 180 },
]
function time(value: string | number) { return value ? new Date(Number(value)).toLocaleString() : '—' }
async function load() {
  const request = ++generation
  if (!connectionId.value || !channelId.value) { rows.value = []; total.value = 0; loading.value = false; return }
  loading.value = true; error.value = ''
  try {
    const result = await api.communityMessages({ connectionId: connectionId.value, channelId: channelId.value, keyword: keyword.value, messageId: messageId.value, senderId: senderId.value, mentionedUserId: mentionedUserId.value, category: category.value, recalled: recalled.value, page: page.value, size: size.value })
    if (request !== generation) return
    rows.value = result.records; total.value = Number(result.total)
    if (page.value > 1 && (page.value - 1) * size.value >= total.value) page.value = Math.max(1, Math.ceil(total.value / size.value))
  } catch (e) { if (request === generation) error.value = e instanceof Error ? e.message : '消息检索失败' }
  finally { if (request === generation) loading.value = false }
}
function filter() { if (page.value === 1) void load(); else page.value = 1 }
function reset() { keyword.value = ''; messageId.value = ''; senderId.value = ''; mentionedUserId.value = ''; category.value = ''; recalled.value = ''; filter() }
watch([page, size], load)
watch([connectionId, channelId], async () => {
  senderId.value = ''; mentionedUserId.value = ''; members.value = []; rows.value = []; total.value = 0
  const request = ++membersGeneration
  page.value = 1; void load()
  if (!connectionId.value || !channelId.value) return
  try {
    const result = await api.communityParticipants(connectionId.value, channelId.value)
    if (request === membersGeneration) members.value = result
  } catch { /* 检索接口负责显示当前群的功能错误，选择器保持为空。 */ }
})
</script>
<template>
  <YdTablePageLayout title="群消息检索" :show-search="false">
    <template #table>
      <div class="flex h-full min-h-0 flex-col gap-4">
        <YdListToolbar v-model:keyword="keyword" title="消息记录" placeholder="搜索正文、昵称、成员 ID 或消息 ID" @search="filter" @clear="filter">
          <template #filters>
            <YdFilterSelect v-model="connectionId" :width="200" :options="connectionOptions" placeholder="消息连接" aria-label="消息连接" />
            <YdFilterSelect v-model="channelId" :width="200" :options="groupOptions" placeholder="群聊" aria-label="群聊" />
            <YdFilterSelect v-model="senderId" :width="240" :options="memberOptions" placeholder="发送者" aria-label="发送者" allow-search />
            <YdFilterSelect v-model="mentionedUserId" :width="240" :options="memberOptions" placeholder="被提及成员" aria-label="被提及成员" allow-search />
            <YdFilterSelect v-model="category" :width="160" :options="categories" placeholder="消息分类" aria-label="消息分类" />
            <YdFilterSelect v-model="recalled" :width="160" :options="recalledStates" placeholder="撤回状态" aria-label="撤回状态" />
          </template>
          <template #actions><YdButton variant="outline" @click="reset">重置</YdButton><YdButton :disabled="!channelId || loading" @click="filter">筛选</YdButton></template>
        </YdListToolbar>
        <div class="flex flex-wrap items-end gap-3">
          <label class="flex flex-col gap-1 text-xs text-muted-foreground">按消息 ID 精确查询
            <YdInput v-model="messageId" class="h-9 w-72 rounded-md border bg-background px-3 text-sm text-foreground" placeholder="粘贴原始消息 ID 或序号" @keyup.enter="filter" />
          </label>
          <YdButton variant="outline" :disabled="!channelId || loading" @click="filter">查询消息 ID</YdButton>
        </div>
        <YdAlert v-if="scopeError || error" variant="destructive" title="检索未完成">{{ scopeError || error }}</YdAlert>
        <YdButton v-if="scopeError" variant="outline" class="self-start" @click="retryScope">重试群列表</YdButton>
        <YdAlert v-else-if="!channelId" title="请选择群聊">没有收到群消息时，请先在策略页确认连接、群聊和消息接收设置。</YdAlert>
        <div class="min-h-0 flex-1 overflow-auto"><YdLoadingOverlay :loading="loading">
          <YdResponsiveTable v-if="channelId && !error" :columns="columns" :data="rows" row-key="id" empty-text="本群没有匹配的留存消息">
            <template #cell-senderName="{ row }"><div class="space-y-0.5"><p>{{ row.original.senderName }}</p><p class="text-xs text-muted-foreground">{{ row.original.senderId }}</p></div></template>
            <template #cell-content="{ row }"><p class="max-w-2xl whitespace-pre-wrap break-words">{{ row.original.content }}</p><p class="text-xs text-muted-foreground">ID: {{ row.original.messageId }}</p></template>
            <template #cell-category="{ row }">{{ categoryLabel[row.original.category || 'text'] || '其他' }}</template>
            <template #cell-recalled="{ row }"><span :class="row.original.recalled ? 'text-destructive' : 'text-muted-foreground'">{{ row.original.recalled ? '已撤回' : '未撤回' }}</span></template>
            <template #cell-receivedAt="{ row }">{{ time(row.original.receivedAt) }}</template>
            <template #card="{ row }"><div class="space-y-2"><p class="font-medium">{{ row.senderName }} <span class="text-xs text-muted-foreground">{{ row.senderId }}</span></p><p class="whitespace-pre-wrap break-words">{{ row.content }}</p><p class="text-xs text-muted-foreground">{{ categoryLabel[row.category || 'text'] || '其他' }} · {{ row.recalled ? '已撤回' : '未撤回' }} · {{ time(row.receivedAt) }}</p><p class="text-xs text-muted-foreground">ID: {{ row.messageId }}</p></div></template>
          </YdResponsiveTable>
        </YdLoadingOverlay></div>
      </div>
    </template>
    <template #footer>
      <div class="w-full space-y-2">
        <YdPagination v-if="channelId" v-model:page="page" v-model:size="size" :total="total" />
        <p class="text-xs text-muted-foreground">仅检索本群留存消息；撤回不会删除原文，而是在原记录上标注撤回人与时间。群内可发送 /搜消息 关键词、/谁at我，末尾加「页:2」翻页。</p>
      </div>
    </template>
  </YdTablePageLayout>
</template>
