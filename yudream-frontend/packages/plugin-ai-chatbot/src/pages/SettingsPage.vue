<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AiAgent, AiProviderOption, GroupPolicy, Option } from '../types'
import { computed, onMounted, reactive, ref } from 'vue'
import {
  YdAlert, YdButton, YdEmpty, YdFilterSelect, YdForm, YdFormItem, YdInput,
  YdListToolbar, YdLoadingOverlay, YdMultiSelect, YdNumberField, YdPageHeader,
  YdResponsiveEnhancedTable, YdSelect, YdSettingsLayout, YdSettingsSection,
  YdSwitch, YdTag, YdTextarea, useYdToast, type ActionMenuItem, type TableColumn,
} from '@yudream/components'
import { createAiChatbotApi } from '../api/ai-chatbot-api'
import { resolveGroupAgentCode, toGroupAgentOptions } from '../config/group-agent-options'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAiChatbotApi(props.sdk)
const toast = useYdToast()
type PolicyForm = Omit<GroupPolicy, 'quietHoursStart' | 'quietHoursEnd'> & { quietHoursStart: string; quietHoursEnd: string }
const form = reactive<PolicyForm>({ connectionId: '', channelId: '', enabled: true, randomProbability: 0.03, groupContextLimit: 12, personalContextLimit: 16, contextExpansionLimit: 12, cooldownSeconds: 30, hourlyReplyLimit: 30, quietHoursStart: '', quietHoursEnd: '', systemPrompt: '你是 YuDream 群聊助手，回答简短、友好、准确。', persona: '', randomToolCallingEnabled: false, longTermMemoryEnabled: false, semanticMemoryTopK: 5, agentCode: 'builtin-group-chatbot', providerCode: '', modelCode: '', profileProviderCode: '', profileModelCode: '', profileAnalysisMessageCount: 20, profileAutoAnalysisIntervalMinutes: 0, groupToolOpenAccess: true, mentionReplyInjection: '' })
const saving = ref(false)
const loading = ref(false)
const reading = ref(false)
const groupsLoading = ref(false)
const ready = ref(false)
const policyReadFailed = ref(false)
const error = ref('')
const groupError = ref('')
const policies = ref<GroupPolicy[]>([])
const connections = ref<Option[]>([])
const groups = ref<Option[]>([])
const agents = ref<AiAgent[]>([])
const aiProviders = ref<AiProviderOption[]>([])
const connectionIds = ref<string[]>([])
const channelIds = ref<string[]>([])
const extraGroupId = ref('')
const keyword = ref('')
const status = ref('all')
let groupRequest = 0
let policyRequest = 0

const activeSection = ref('targets')
const sectionList = [
  { icon: 'i-ri:team-line', label: '目标群聊', value: 'targets' },
  { icon: 'i-ri:chat-3-line', label: '回复与频率', value: 'reply' },
  { icon: 'i-ri:file-text-line', label: '上下文与人设', value: 'context' },
  { icon: 'i-ri:user-heart-line', label: '画像分析', value: 'profiles' },
  { icon: 'i-ri:brain-line', label: '工具与记忆', value: 'memory' },
]
const busy = computed(() => loading.value || reading.value || saving.value)
const canSave = computed(() => ready.value && !busy.value && !groupsLoading.value && !groupError.value && !policyReadFailed.value && connectionIds.value.length > 0 && channelIds.value.length > 0)
function protocolLabel(item: Option) {
  return item.protocol === 'official' ? '官方 QQ' : item.protocol === 'milky' ? 'Milky' : item.platform || '未知平台'
}
function connectionName(id: string) { return connections.value.find(item => item.id === id)?.name || id }
function groupName(id: string) { return groups.value.find(item => item.id === id)?.name || id }
const connectionOptions = computed(() => connections.value.map(item => ({ label: `${item.name}（${protocolLabel(item)}）`, value: item.id })))
const groupOptions = computed(() => {
  const options = new Map(groups.value.map(item => [item.id, { label: item.name && item.name !== item.id ? `${item.name}（${item.id}）` : item.id, value: item.id }]))
  for (const item of policies.value.filter(item => connectionIds.value.includes(item.connectionId))) {
    if (!options.has(item.channelId)) options.set(item.channelId, { label: item.channelId, value: item.channelId })
  }
  for (const id of channelIds.value) if (!options.has(id)) options.set(id, { label: id, value: id })
  return [...options.values()]
})
const targetSummary = computed(() => {
  if (!connectionIds.value.length || !channelIds.value.length) return '尚未选择保存目标，请先在「目标群聊」选择连接和群聊。'
  if (connectionIds.value.length === 1 && channelIds.value.length === 1) return `当前目标：${connectionName(connectionIds.value[0])} / ${groupName(channelIds.value[0])}`
  return `当前目标：${connectionIds.value.length} 个连接 × ${channelIds.value.length} 个群聊，将批量应用同一套配置。`
})
const agentOptions = computed(() => toGroupAgentOptions(agents.value))
const profileProviderOptions = computed(() => [{ label: '跟随对话模型 / 宿主默认', value: '' }, ...aiProviders.value.map(provider => ({ label: provider.name || provider.code, value: provider.code }))])
const profileModelOptions = computed(() => [
  { label: '使用供应商默认模型', value: '' },
  ...(aiProviders.value.find(item => item.code === form.profileProviderCode)?.models || []).map(model => ({ label: model.name || model.code, value: model.code })),
])
const filteredPolicies = computed(() => {
  const text = keyword.value.trim().toLocaleLowerCase()
  return policies.value.filter(item => (status.value === 'all' || String(item.enabled) === status.value)
    && (!text || [connectionName(item.connectionId), item.connectionId, item.channelId].some(value => value.toLocaleLowerCase().includes(text))))
    .sort((a, b) => connectionName(a.connectionId).localeCompare(connectionName(b.connectionId), 'zh-CN', { numeric: true }) || a.channelId.localeCompare(b.channelId, 'zh-CN', { numeric: true }))
})
const columns: TableColumn<GroupPolicy>[] = [
  { id: 'target', header: '连接 / 群聊', fixed: 'left', minWidth: 220 },
  { id: 'enabled', header: '状态', width: 100 },
  { accessorKey: 'randomProbability', header: '随机回复概率', width: 130 },
]
const rowActions: ActionMenuItem<GroupPolicy>[] = [{ label: '读取配置', onClick: item => selectPolicy(item), disabled: () => busy.value || groupsLoading.value }]

function apply(policy: GroupPolicy) {
  Object.assign(form, policy, { profileProviderCode: policy.profileProviderCode || '', profileModelCode: policy.profileModelCode || '', mentionReplyInjection: policy.mentionReplyInjection || '', quietHoursStart: policy.quietHoursStart ?? '', quietHoursEnd: policy.quietHoursEnd ?? '' })
}
function resetReadState() {
  policyRequest += 1
  reading.value = false
  policyReadFailed.value = false
  error.value = ''
}
async function initialize() {
  if (busy.value) return
  loading.value = true
  ready.value = false
  error.value = ''
  try {
    const [saved, connectionValues, agentValues, providerValues] = await Promise.all([api.policies(), api.connections(), api.agents(), api.aiProviders()])
    policies.value = saved
    connections.value = connectionValues
    agents.value = agentValues
    aiProviders.value = providerValues
    form.agentCode = resolveGroupAgentCode(agentOptions.value, form.agentCode)
    ready.value = true
  }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '加载配置和选项失败，请重试后再保存。' }
  finally { loading.value = false }
}
async function loadGroups() {
  const request = ++groupRequest
  groupError.value = ''
  groups.value = []
  if (!connectionIds.value.length) { groupsLoading.value = false; return }
  const selectedConnections = [...connectionIds.value]
  groupsLoading.value = true
  try {
    const result = await Promise.all(selectedConnections.map(connectionId => api.groups(connectionId)))
    if (request === groupRequest) groups.value = [...new Map(result.flat().map(group => [group.id, group])).values()]
  }
  catch (cause) {
    if (request === groupRequest) groupError.value = cause instanceof Error ? cause.message : '加载群聊选项失败'
  }
  finally { if (request === groupRequest) groupsLoading.value = false }
}
function changeConnections() {
  resetReadState()
  channelIds.value = []
  extraGroupId.value = ''
  void loadGroups()
}
function changeChannels() { resetReadState() }
function addExtraGroup() {
  const id = extraGroupId.value.trim()
  if (!id || !connectionIds.value.length || busy.value || groupsLoading.value || !ready.value) return
  resetReadState()
  if (!channelIds.value.includes(id)) channelIds.value = [...channelIds.value, id]
  extraGroupId.value = ''
}
async function selectPolicy(policy: GroupPolicy) {
  if (busy.value) return
  resetReadState()
  connectionIds.value = [policy.connectionId]
  channelIds.value = [policy.channelId]
  extraGroupId.value = ''
  apply(policy)
  await loadGroups()
  toast.success('已读取该群配置，保存目标已同步切换')
}
async function loadPolicy() {
  if (connectionIds.value.length !== 1 || channelIds.value.length !== 1 || busy.value) return
  const request = ++policyRequest
  const connectionId = connectionIds.value[0]
  const channelId = channelIds.value[0]
  reading.value = true
  policyReadFailed.value = true
  error.value = ''
  try {
    const policy = await api.policy(connectionId, channelId)
    if (request !== policyRequest) return
    apply(policy)
    policyReadFailed.value = false
    toast.success('已读取该群配置')
  }
  catch (cause) {
    if (request === policyRequest) error.value = cause instanceof Error ? cause.message : '读取群配置失败，请重试后再保存。'
  }
  finally { if (request === policyRequest) reading.value = false }
}
async function save() {
  if (!canSave.value) return
  const timePattern = /^([01]\d|2[0-3]):[0-5]\d$/
  if ([form.quietHoursStart, form.quietHoursEnd].some(value => value && !timePattern.test(value))) {
    error.value = '静默时间请使用 HH:mm 格式，例如 22:30。'
    activeSection.value = 'reply'
    return
  }
  if (Boolean(form.quietHoursStart) !== Boolean(form.quietHoursEnd)) {
    error.value = '请同时填写静默开始和结束时间，或同时留空。'
    activeSection.value = 'reply'
    return
  }
  saving.value = true
  error.value = ''
  try {
    const policy = { ...form, quietHoursStart: form.quietHoursStart || null, quietHoursEnd: form.quietHoursEnd || null }
    const saved = await api.saveBatch([...connectionIds.value], [...channelIds.value], policy)
    const updated = new Map(policies.value.map(item => [`${item.connectionId}:${item.channelId}`, item]))
    for (const item of saved) updated.set(`${item.connectionId}:${item.channelId}`, item)
    policies.value = [...updated.values()]
    if (saved.length === 1) apply(saved[0])
    toast.success('配置已保存，下一条群消息立即按新策略处理')
  }
  catch (cause) { error.value = cause instanceof Error ? cause.message : '保存失败，请重试。' }
  finally { saving.value = false }
}
onMounted(initialize)
</script>

<template>
  <div class="ac-settings-page">
    <YdPageHeader title="AI 群聊机器人配置" description="先选择目标群聊，再分区设置回复、上下文、画像和工具；保存会应用所有分区。">
      <YdButton variant="outline" :loading="loading" :disabled="reading || saving" @click="initialize">重新加载</YdButton>
      <YdButton :loading="saving" :disabled="!canSave" @click="save">保存配置</YdButton>
    </YdPageHeader>
    <div class="ac-settings-notices">
      <YdAlert v-if="error" variant="destructive" title="配置操作未完成" :description="error" />
      <p class="ac-target-summary">{{ targetSummary }}</p>
    </div>
    <YdLoadingOverlay :loading="loading || reading || saving">
      <YdSettingsLayout v-model="activeSection" :list="sectionList" surface width-class="max-w-6xl">
        <template #targets>
          <YdSettingsSection title="目标群聊" description="读取已有配置会同时切换保存目标。选择多个群聊后，保存会将当前表单批量应用到所选群聊。">
            <YdForm :model="form" :disabled="busy || !ready" class="ac-settings-form">
              <div class="ac-form-grid">
                <YdFormItem label="机器人连接（可多选）">
                  <YdMultiSelect v-model="connectionIds" :options="connectionOptions" placeholder="选择连接" @change="changeConnections" />
                </YdFormItem>
                <YdFormItem label="群聊（可多选）" extra="群聊选项来自所选连接的群消息及已保存配置；多个连接会合并群聊选项，并按连接与群聊组合批量保存。">
                  <YdMultiSelect v-model="channelIds" :options="groupOptions" placeholder="选择群聊" :disabled="!connectionIds.length || groupsLoading || busy || !ready" @change="changeChannels" />
                </YdFormItem>
                <YdFormItem label="补充官方群 openid" extra="官方 QQ 没有历史群列表；无法找到目标群时，可粘贴已知群 openid 添加。">
                  <div class="ac-inline-input">
                    <YdInput v-model="extraGroupId" placeholder="输入群 openid" :disabled="!connectionIds.length || groupsLoading || busy || !ready" @keydown.enter.prevent="addExtraGroup" />
                    <YdButton variant="outline" :disabled="!extraGroupId.trim() || !connectionIds.length || groupsLoading || busy || !ready" @click="addExtraGroup">添加</YdButton>
                  </div>
                </YdFormItem>
              </div>
            </YdForm>
            <YdAlert v-if="groupError" variant="destructive" title="群聊选项加载失败" :description="groupError">
              <YdButton size="sm" variant="outline" :loading="groupsLoading" @click="loadGroups">重试加载群聊</YdButton>
            </YdAlert>
            <div class="ac-settings-actions">
              <YdButton variant="outline" :loading="reading || groupsLoading" :disabled="connectionIds.length !== 1 || channelIds.length !== 1 || busy || !ready || !!groupError" @click="loadPolicy">读取此群配置</YdButton>
              <span class="ac-field-help">未读取时，当前表单可作为批量配置模板。</span>
            </div>
            <YdListToolbar v-model:keyword="keyword" title="已配置群聊" placeholder="搜索连接名称 / 群聊标识">
              <template #filters>
                <YdFilterSelect v-model="status" :width="200" :options="[{ label: '全部状态', value: 'all' }, { label: '已启用', value: 'true' }, { label: '已停用', value: 'false' }]" aria-label="配置状态" />
              </template>
            </YdListToolbar>
            <YdResponsiveEnhancedTable :columns="columns" :data="filteredPolicies" :actions="rowActions" :row-key="(row: GroupPolicy) => `${row.connectionId}:${row.channelId}`" empty-text="没有匹配的群配置">
              <template #cell-target="{ row }">
                <div class="ac-target-cell"><strong>{{ connectionName(row.original.connectionId) }}</strong><span>{{ row.original.channelId }}</span></div>
              </template>
              <template #cell-enabled="{ row }"><YdTag :variant="row.original.enabled ? 'default' : 'secondary'">{{ row.original.enabled ? '已启用' : '已停用' }}</YdTag></template>
              <template #empty><YdEmpty :description="policies.length ? '没有匹配的群配置' : '尚未保存任何群配置'" /></template>
            </YdResponsiveEnhancedTable>
          </YdSettingsSection>
        </template>

        <template #reply>
          <YdSettingsSection title="回复与频率" description="控制机器人启用状态、随机回复频率与静默时段。">
            <YdForm :model="form" :disabled="busy || !ready" class="ac-settings-form">
              <YdFormItem label="启用机器人"><YdSwitch v-model="form.enabled" /></YdFormItem>
              <div class="ac-form-grid">
                <YdFormItem label="随机回复概率（0–1）"><YdNumberField v-model="form.randomProbability" :min="0" :max="1" :step="0.01" /></YdFormItem>
                <YdFormItem label="冷却时间（秒）" extra="仅限制随机回复。"><YdNumberField v-model="form.cooldownSeconds" :min="1" :max="3600" /></YdFormItem>
                <YdFormItem label="每小时回复上限"><YdNumberField v-model="form.hourlyReplyLimit" :min="1" :max="1000" /></YdFormItem>
                <YdFormItem label="Agent 应用" extra="对话模型和工作流由已发布 Agent 统一编排。"><YdSelect v-model="form.agentCode" :options="agentOptions" placeholder="选择已发布 Agent" /></YdFormItem>
                <YdFormItem label="静默开始（HH:mm）" extra="开始与结束同时留空时，不启用静默时段。"><YdInput v-model="form.quietHoursStart" placeholder="22:30" /></YdFormItem>
                <YdFormItem label="静默结束（HH:mm）"><YdInput v-model="form.quietHoursEnd" placeholder="08:00" /></YdFormItem>
              </div>
            </YdForm>
          </YdSettingsSection>
        </template>

        <template #context>
          <YdSettingsSection title="上下文与人设" description="设置消息上下文长度，以及机器人回复时使用的提示词。">
            <YdForm :model="form" :disabled="busy || !ready" class="ac-settings-form">
              <div class="ac-form-grid">
                <YdFormItem label="群聊上下文条数"><YdNumberField v-model="form.groupContextLimit" :min="0" :max="32" /></YdFormItem>
                <YdFormItem label="个人上下文条数"><YdNumberField v-model="form.personalContextLimit" :min="0" :max="32" /></YdFormItem>
                <YdFormItem label="扩展上下文条数"><YdNumberField v-model="form.contextExpansionLimit" :min="0" :max="32" /></YdFormItem>
              </div>
              <YdFormItem label="系统提示词"><YdTextarea v-model="form.systemPrompt" :rows="5" /></YdFormItem>
              <YdFormItem label="人设"><YdTextarea v-model="form.persona" :rows="3" placeholder="例如：Minecraft 社群管理员，活泼但不过度打扰。" /></YdFormItem>
              <YdFormItem label="@ 回复注入" extra="仅在用户明确 @ 机器人时追加到提示词。"><YdTextarea v-model="form.mentionReplyInjection" :rows="3" placeholder="例如：优先结合知识库回答并附上来源。" /></YdFormItem>
            </YdForm>
          </YdSettingsSection>
        </template>

        <template #profiles>
          <YdSettingsSection title="画像分析" description="为用户画像单独选择分析模型，并控制采样数量与自动更新周期。">
            <YdForm :model="form" :disabled="busy || !ready" class="ac-settings-form">
              <div class="ac-form-grid">
                <YdFormItem label="画像分析供应商"><YdSelect :model-value="form.profileProviderCode" :options="profileProviderOptions" @update:model-value="(value: unknown) => { form.profileProviderCode = typeof value === 'string' ? value : ''; form.profileModelCode = '' }" /></YdFormItem>
                <YdFormItem label="画像分析模型"><YdSelect v-model="form.profileModelCode" :options="profileModelOptions" :disabled="!form.profileProviderCode || busy || !ready" /></YdFormItem>
                <YdFormItem label="画像分析消息数" extra="从互动记录与近一天消息库各随机抽取不超过该条数；批量分析时跳过证据不足的用户。"><YdNumberField v-model="form.profileAnalysisMessageCount" :min="1" :max="200" /></YdFormItem>
                <YdFormItem label="画像自动更新间隔（分钟）" extra="0 表示关闭。开启后每分钟检查一次，对证据充足且超过该间隔的用户重新分析画像。"><YdNumberField v-model="form.profileAutoAnalysisIntervalMinutes" :min="0" :max="10080" /></YdFormItem>
              </div>
            </YdForm>
          </YdSettingsSection>
        </template>

        <template #memory>
          <YdSettingsSection title="工具与长期记忆" description="工具调用（含 Wiki 检索与配图）由所选 Agent 的工作流统一调度。">
            <YdForm :model="form" :disabled="busy || !ready" class="ac-settings-form">
              <YdFormItem label="随机回复时允许调用工具"><YdSwitch v-model="form.randomToolCallingEnabled" /></YdFormItem>
              <YdFormItem label="群内开放只读工具" extra="开启后，群内成员使用只读工具不要求绑定账号权限。"><YdSwitch v-model="form.groupToolOpenAccess" /></YdFormItem>
              <YdFormItem label="启用长期向量记忆"><YdSwitch v-model="form.longTermMemoryEnabled" /></YdFormItem>
              <div class="ac-form-grid">
                <YdFormItem label="记忆召回条数" extra="启用长期向量记忆时生效。"><YdNumberField v-model="form.semanticMemoryTopK" :min="1" :max="20" :disabled="!form.longTermMemoryEnabled || busy || !ready" /></YdFormItem>
              </div>
            </YdForm>
          </YdSettingsSection>
        </template>
      </YdSettingsLayout>
    </YdLoadingOverlay>
  </div>
</template>
