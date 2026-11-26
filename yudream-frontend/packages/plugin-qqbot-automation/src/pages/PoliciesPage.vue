<script setup lang="ts">
import {
  YdAlert,
  YdButton,
  YdDrawer,
  YdEmpty,
  YdIcon,
  YdInput,
  YdLoadingOverlay,
  YdPageHeader,
  YdPagination,
  YdResponsiveEnhancedTable,
  YdSelect,
  YdSettingsLayout,
  YdSettingsSection,
  YdTag,
  useYdModal,
  useYdToast,
  type ActionMenuItem,
  type TableColumn,
  type YdTablePickerQuery,
  type YdTablePickerResult,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onMounted, ref, watch } from 'vue'
import { createQqbotAutomationApi } from '../api/qqbot-automation-api'
import PolicyFieldsForm from '../components/PolicyFieldsForm.vue'
import GroupDiagnosticsPanel from '../components/GroupDiagnosticsPanel.vue'
import {
  POLICY_OVERRIDE_FIELDS,
  completeOverride,
  emptyOverride,
  emptyPolicy,
  formatGroupLabel,
  policyFromOverride,
  type AutomationPolicy,
  type AutomationPolicyOverride,
  type AiProviderOption,
  type Option,
  type UserOption,
} from '../types'

type UserPickerRow = UserOption & { label: string }

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createQqbotAutomationApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()

const connections = ref<Option[]>([])
const groups = ref<Option[]>([])
const aiProviders = ref<AiProviderOption[]>([])
const connectionId = ref('')
const defaultPolicy = ref<AutomationPolicy>(emptyPolicy())
const defaultDraft = ref<AutomationPolicyOverride>(completeOverride(emptyPolicy()))
const overrides = ref<AutomationPolicyOverride[]>([])
const loading = ref(false)
const savingDefault = ref(false)
const savingOverride = ref(false)
const error = ref('')
const page = ref(1)
const size = ref(10)
const total = ref(0)
const editorOpen = ref(false)
const editorChannelId = ref('')
const extraGroupId = ref('')
const identifyChannelId = ref('')
const editorDraft = ref<AutomationPolicyOverride>(emptyOverride())
const userLabelCache = ref<Record<string, string>>({})
const aliasDraft = ref('')
const savingAlias = ref(false)
const identifyingGroupId = ref('')

/** 设置页分区：页头动作随激活分区切换 */
const activeSection = ref('connection')
const sectionList: { icon?: string, label: string, value: string }[] = [
  { icon: 'i-ri:links-line', label: 'QQ 连接', value: 'connection' },
  { icon: 'i-ri:shield-keyhole-line', label: '连接默认策略', value: 'default' },
  { icon: 'i-ri:team-line', label: '群级覆盖', value: 'overrides' },
  { icon: 'i-ri:folder-3-line', label: '媒体处理', value: 'media' },
  { icon: 'i-ri:stethoscope-line', label: '运行诊断', value: 'diagnostics' },
]

function protocolLabel(item: Option) {
  if (item.protocol === 'official') {
    return '官方 QQ'
  }
  if (item.protocol === 'milky') {
    return 'Milky'
  }
  return item.platform || '未知平台'
}

function protocolVariant(item: Option | undefined) {
  return item?.protocol === 'official' ? 'default' as const : 'secondary' as const
}

const currentConnection = computed(() => connections.value.find(item => item.id === connectionId.value))
const connectionOptions = computed(() => connections.value.map(item => ({ label: `${item.name}（${protocolLabel(item)}）`, value: item.id })))
const groupOptions = computed(() => {
  const known = groups.value.map(item => ({ label: formatGroupLabel(item), value: item.id }))
  const knownIds = new Set(known.map(item => item.value))
  const extras = [editorChannelId.value, ...overrides.value.map(item => item.channelId)]
    .filter(id => id && !knownIds.has(id))
    .map(id => ({ label: formatGroupLabel({ id }), value: id }))
  return [...known, ...extras]
})
const editorTitle = computed(() => editorChannelId.value ? `群级覆盖：${groupName(editorChannelId.value)}` : '新增群级覆盖')

const columns: TableColumn<AutomationPolicyOverride>[] = [
  { fixed: 'left', id: 'group', header: '群聊', minWidth: 160 },
  { id: 'capabilities', header: '群功能', minWidth: 180 },
  { id: 'overrides', header: '自定义', width: 76 },
]


/** 行操作统一收进操作菜单，删除保持确认流程 */
const rowActions: ActionMenuItem<AutomationPolicyOverride>[] = [
  { label: '编辑', icon: 'morph:pencil', onClick: row => openEdit(row) },
  { label: '删除', icon: 'morph:trash-2', danger: true, onClick: row => confirmDelete(row) },
]

function groupName(channelId: string) {
  const group = groups.value.find(item => item.id === channelId)
  return group ? formatGroupLabel(group) : formatGroupLabel({ id: channelId })
}

function upsertGroup(row: Option) {
  const next = { ...row, id: row.id, name: row.name || row.alias || row.sourceName || row.id }
  const index = groups.value.findIndex(item => item.id === next.id)
  if (index >= 0) {
    groups.value[index] = { ...groups.value[index], ...next }
  }
  else {
    groups.value = [...groups.value, next]
  }
}

async function saveAlias() {
  const channelId = identifyChannelId.value.trim()
  if (!connectionId.value || !channelId) {
    toast.error('请先选择要备注的群')
    return
  }
  savingAlias.value = true
  try {
    const saved = await api.saveGroupAlias({ connectionId: connectionId.value, channelId, alias: aliasDraft.value.trim() })
    upsertGroup(saved)
    toast.success(saved.alias ? '群备注已保存' : '群备注已清除')
  }
  catch (cause) {
    showError(cause, '保存群备注失败')
  }
  finally {
    savingAlias.value = false
  }
}

async function identifyGroup(channelId: string) {
  if (!connectionId.value || !channelId) return
  identifyingGroupId.value = channelId
  try {
    await api.identifyGroup({ connectionId: connectionId.value, channelId })
    toast.success('已向该群发送识别消息，打开对应 QQ 群即可确认')
  }
  catch (cause) {
    showError(cause, '发送识别消息失败')
  }
  finally {
    identifyingGroupId.value = ''
  }
}

function countOverrides(override: AutomationPolicyOverride) {
  return POLICY_OVERRIDE_FIELDS.filter(field => override[field] != null).length
}


function mediaState(override: AutomationPolicyOverride) {
  if (override.mediaEnabled === null) return '继承默认'
  return override.mediaEnabled ? '已开启' : '已关闭'
}

function riskState(override: AutomationPolicyOverride) {
  if (override.riskMonitorEnabled === null) return '继承默认'
  return override.riskMonitorEnabled ? '已开启' : '已关闭'
}

async function fetchUserOptions(query: YdTablePickerQuery): Promise<YdTablePickerResult<UserPickerRow>> {
  try {
    const result = await api.userOptions(query.keyword, query.page, query.size)
    const list = result.records.map(user => ({ ...user, label: user.nickname || user.username || user.id }))
    for (const row of list) {
      userLabelCache.value[row.id] = row.label
    }
    return { list, total: Number(result.total) || 0 }
  }
  catch {
    return { list: [], total: 0 }
  }
}

function showError(value: unknown, fallback: string) {
  error.value = value instanceof Error && value.message ? value.message : fallback
  toast.error(error.value)
}

async function loadCurrentConnection() {
  if (!connectionId.value) return
  loading.value = true
  error.value = ''
  try {
    const [policy, connectionGroups] = await Promise.all([
      api.defaultPolicy(connectionId.value),
      api.groups(connectionId.value),
    ])
    defaultPolicy.value = policy
    defaultDraft.value = completeOverride(policy)
    groups.value = connectionGroups
    await loadOverrides()
  }
  catch (cause) {
    showError(cause, '加载连接策略失败')
  }
  finally {
    loading.value = false
  }
}

async function loadOverrides() {
  if (!connectionId.value) {
    overrides.value = []
    total.value = 0
    return
  }
  try {
    const result = await api.groupOverrides(connectionId.value, page.value, size.value)
    overrides.value = result.records
    total.value = result.total
  }
  catch (cause) {
    showError(cause, '加载群级覆盖失败')
  }
}

async function saveDefault() {
  if (!connectionId.value) return
  savingDefault.value = true
  try {
    const saved = await api.saveDefaultPolicy({ ...policyFromOverride(defaultDraft.value), connectionId: connectionId.value, channelId: '' })
    defaultPolicy.value = saved
    defaultDraft.value = completeOverride(saved)
    toast.success('连接默认策略已保存')
  }
  catch (cause) {
    showError(cause, '保存连接默认策略失败')
  }
  finally {
    savingDefault.value = false
  }
}

function openCreate() {
  editorChannelId.value = ''
  extraGroupId.value = ''
  editorDraft.value = emptyOverride(connectionId.value)
  editorOpen.value = true
}

function addExtraGroup() {
  const id = extraGroupId.value.trim()
  if (!id) return
  editorChannelId.value = id
  extraGroupId.value = ''
  if (!groups.value.some(item => item.id === id)) {
    upsertGroup({ id, name: id })
  }
}

async function openEdit(row: AutomationPolicyOverride) {
  editorChannelId.value = row.channelId
  editorDraft.value = { ...row, approvedAnswers: row.approvedAnswers ? [...row.approvedAnswers] : null, rejectedAnswers: row.rejectedAnswers ? [...row.rejectedAnswers] : null }
  editorOpen.value = true
  try {
    const current = await api.groupOverride(connectionId.value, row.channelId)
    if (current) editorDraft.value = current
  }
  catch (cause) {
    showError(cause, '加载群级覆盖详情失败')
  }
}

function closeEditor() {
  editorOpen.value = false
  editorChannelId.value = ''
  extraGroupId.value = ''
  editorDraft.value = emptyOverride(connectionId.value)
}

async function saveOverride() {
  const channelId = editorChannelId.value
  if (!connectionId.value || !channelId) {
    toast.error('请选择需要配置的群聊')
    return
  }
  savingOverride.value = true
  try {
    await api.saveGroupOverride({ ...editorDraft.value, connectionId: connectionId.value, channelId })
    toast.success('群级覆盖已保存')
    closeEditor()
    await loadOverrides()
  }
  catch (cause) {
    showError(cause, '保存群级覆盖失败')
  }
  finally {
    savingOverride.value = false
  }
}

function confirmDelete(row: AutomationPolicyOverride) {
  modal.confirm({
    title: '删除群级覆盖',
    description: `删除后，“${groupName(row.channelId)}”将恢复使用连接默认策略。`,
    confirmButtonText: '删除覆盖',
    onConfirm: async () => {
      try {
        await api.deleteGroupOverride(connectionId.value, row.channelId)
        toast.success('群级覆盖已删除')
        if (overrides.value.length === 1 && page.value > 1) page.value -= 1
        await loadOverrides()
      }
      catch (cause) {
        showError(cause, '删除群级覆盖失败')
      }
    },
  })
}

function applyEditorPreset(kind: 'review' | 'community') {
  editorDraft.value = { ...editorDraft.value, enabled: true, joinVerificationEnabled: kind === 'review', websiteApprovalRequired: kind === 'review', mediaEnabled: kind !== 'review' }
}

function changeConnection(value: unknown) {
  connectionId.value = String(value ?? '')
}

watch(connectionId, () => {
  page.value = 1
  groups.value = []
  overrides.value = []
  total.value = 0
  identifyChannelId.value = ''
  aliasDraft.value = ''
  extraGroupId.value = ''
  defaultPolicy.value = emptyPolicy(connectionId.value)
  defaultDraft.value = completeOverride(defaultPolicy.value)
  if (connectionId.value) void loadCurrentConnection()
})

watch(identifyChannelId, (channelId) => {
  const group = groups.value.find(item => item.id === channelId)
  aliasDraft.value = group?.alias || ''
})

watch([page, size], () => {
  if (connectionId.value) void loadOverrides()
})

onMounted(async () => {
  try {
    const [connectionOptions, providers] = await Promise.all([api.connections(), api.aiOptions()])
    connections.value = connectionOptions
    if (!connectionId.value && connectionOptions.length === 1) connectionId.value = connectionOptions[0]!.id
    aiProviders.value = providers
  }
  catch (cause) {
    showError(cause, '加载 QQ 连接失败')
  }
})
</script>

<template>
  <div class="settings-page-shell">
    <YdPageHeader
      title="群自动化策略"
      description="按分区维护 QQ 连接、连接默认策略、群级覆盖与媒体存储。"
      class="mb-0"
    >
      <YdButton v-if="activeSection === 'connection'" variant="outline" :disabled="!connectionId || loading" @click="loadCurrentConnection">
        <YdIcon name="i-lucide:refresh-cw" />
        刷新
      </YdButton>
      <YdButton v-else-if="activeSection === 'default'" :loading="savingDefault" :disabled="!connectionId || loading" @click="saveDefault">
        <YdIcon name="i-lucide:save" />
        保存默认策略
      </YdButton>
      <YdButton v-else-if="activeSection === 'overrides'" :disabled="!connectionId || loading" @click="openCreate">
        <YdIcon name="i-lucide:plus" />
        新增群级覆盖
      </YdButton>
    </YdPageHeader>

    <YdAlert v-if="error" variant="destructive" title="操作未完成" :description="error" class="mx-5 mt-4" />

    <YdSettingsLayout
      v-model="activeSection"
      :list="sectionList"
      surface
      scroll
      width-class="max-w-[880px]"
    >
      <template #connection>
        <YdSettingsSection title="QQ 连接" description="切换连接后加载该连接的默认策略与群级覆盖。">
          <div class="qa-select-row">
            <YdSelect
              placeholder="选择连接"
              :model-value="connectionId"
              :options="connectionOptions"
              :disabled="loading"
              @update:model-value="changeConnection"
            />
          </div>
          <div v-if="connectionId && currentConnection?.protocol === 'official'" class="qa-group-identify">
            <p class="qa-label">官方群识别</p>
            <p class="qa-desc">官方接口通常不给群名。点「发识别消息」后去 QQ 里看哪个群收到了，再给它写备注。</p>
            <div class="qa-fields">
              <div class="qa-field">
                <label class="qa-label">群 openid</label>
                <YdSelect
                  class="w-full"
                  placeholder="选择要识别或备注的群"
                  :model-value="identifyChannelId"
                  :options="groupOptions"
                  @update:model-value="identifyChannelId = String($event ?? '')"
                />
              </div>
              <div class="qa-field">
                <label class="qa-label">后台备注</label>
                <YdInput v-model="aliasDraft" class="w-full" placeholder="如 运营群 / 告警群" maxlength="40" />
              </div>
            </div>
            <div class="qa-actions">
              <YdButton size="sm" variant="outline" :disabled="!identifyChannelId" :loading="identifyingGroupId === identifyChannelId" @click="identifyGroup(identifyChannelId)">发识别消息</YdButton>
              <YdButton size="sm" :disabled="!identifyChannelId" :loading="savingAlias" @click="saveAlias">保存备注</YdButton>
            </div>
          </div>
          <div v-if="currentConnection" class="qa-hint">
            <YdTag :variant="protocolVariant(currentConnection)">{{ protocolLabel(currentConnection) }}</YdTag>
            <span v-if="currentConnection.protocol === 'official'">官方连接：媒体签发公网直链发送；入群审批走官方申请事件（机器人须为群管理员），告警发到单独指定群。官方群选择器默认只有 openid，可用上方「识别」或「备注」区分。</span>
            <span v-else>Milky 连接：媒体经共享目录落盘，支持合并转发与语音。</span>
          </div>
        </YdSettingsSection>
      </template>

      <template #default>
        <YdSettingsSection title="连接默认策略" description="未覆盖的群级字段会使用这里的配置。">
          <PolicyFieldsForm
            v-if="connectionId"
            :base-policy="defaultPolicy"
            :override="defaultDraft"
            :ai-providers="aiProviders"
            :allow-inheritance="false"
            :user-fetcher="fetchUserOptions"
            :user-labels="userLabelCache"
            :group-options="groupOptions"
            @update:override="defaultDraft = $event"
          />
          <div v-else class="qa-empty">选择一个 QQ 连接后配置策略。</div>
        </YdSettingsSection>
      </template>

      <template #diagnostics>
        <YdSettingsSection title="群自动化运行诊断" description="读取已保存策略并检查官方 QQ 群管理能力，定位功能未触发的原因。">
          <GroupDiagnosticsPanel :connection-id="connectionId" :groups="groups" :inspect="api.groupDiagnostics" />
        </YdSettingsSection>
      </template>

      <template #overrides>
        <YdSettingsSection title="群级覆盖" description="只保存需要差异化的字段；删除覆盖后立即恢复继承。">
          <YdLoadingOverlay :loading="loading">
            <YdEmpty v-if="!overrides.length && !loading" description="还没有单独配置的群。新增群策略，为审核群或交流群分配功能。">
              <YdButton :disabled="!connectionId" @click="openCreate">配置第一个群</YdButton>
            </YdEmpty>
            <YdResponsiveEnhancedTable v-else
              row-key="channelId"
              table-root-class="rounded-lg overflow-hidden"
              border
              stripe
              column-visibility
              :actions="rowActions"
              :columns="columns"
              :data="overrides"
              empty-text="当前连接还没有群级覆盖"
            >
              <template #cell-group="{ row }"><div class="qa-group-identity"><strong>{{ groupName(row.original.channelId) }}</strong><YdTag variant="secondary">{{ row.original.enabled === null ? '继承默认' : row.original.enabled ? '启用' : '停用' }}</YdTag></div></template>
              <template #cell-capabilities="{ row }"><div class="qa-capabilities"><span>媒体 {{ mediaState(row.original) }}</span><span>审核 {{ row.original.websiteApprovalRequired ? '官网准入' : row.original.joinVerificationEnabled === null ? '继承默认' : row.original.joinVerificationEnabled ? '开启' : '关闭' }}</span><span>风险 {{ riskState(row.original) }}</span></div></template>
              <template #cell-overrides="{ row }">{{ countOverrides(row.original) }} 项</template>
            </YdResponsiveEnhancedTable>
          </YdLoadingOverlay>
          <YdPagination
            v-if="total > size"
            v-model:page="page"
            v-model:size="size"
            :total="total"
          />
        </YdSettingsSection>
      </template>

      <template #media>
        <YdSettingsSection title="媒体处理" description="开启策略中的媒体解析后，机器人自动处理抖音与 B 站公开分享链接。">
          <div class="space-y-4 text-sm">
            <p>B站仅发送公开封面、标题、简介和原视频链接，不下载视频。</p>
            <p>抖音视频不超过 30 MB 时直接发送；超过后自动尝试压缩，压缩后仍超限或压缩失败时改为文件发送。文件最大 200 MB。</p>
            <p>请在官方基础能力中启用“媒体处理”。Docker 部署更新后端镜像后即可使用内置 FFmpeg；运行检测、进程与临时文件由系统统一管理。能力未开启或不可用时，大视频会作为文件发送。</p>
            <p>媒体通过系统文件存储与文件预览发送，请保证文件预览的公开访问地址可用。图文作品每次最多发送 5 张；登录限制、付费内容和平台风控可能导致解析失败，原因可在媒体任务中查看。</p>
          </div>
        </YdSettingsSection>
      </template>
    </YdSettingsLayout>

    <YdDrawer
      v-model="editorOpen"
      :title="editorTitle"
      description="只启用需要差异化的字段，其余字段继续继承连接默认策略。"
      :show-cancel-button="true"
      cancel-button-text="取消"
      confirm-button-text="保存覆盖"
      :confirm-button-loading="savingOverride"
      :confirm-button-disabled="!editorChannelId"
      content-class="qqbot-automation-drawer"
      @confirm="saveOverride"
      @cancel="closeEditor"
      @close="closeEditor"
    >
      <div class="space-y-5">
        <section v-if="!editorChannelId" class="space-y-3 rounded-xl border p-4">
          <label class="text-sm font-medium">群聊</label>
          <YdSelect v-model="editorChannelId" class="w-full" placeholder="选择需要单独配置的群聊" :options="groupOptions" />
          <YdInput v-model="extraGroupId" class="w-full" placeholder="官方群 openid，回车添加" @keydown.enter.prevent="addExtraGroup" />
          <p class="text-xs text-muted-foreground">官方 QQ 没有历史群列表，选项来自本进程收到过的群消息。无法区分时先发识别消息，再给对应群写备注。</p>
        </section>
        <section v-else class="flex items-center gap-3 rounded-xl border bg-muted/30 px-4 py-3">
          <YdIcon name="i-lucide:messages-square" class="text-primary" />
          <div>
            <p class="text-xs text-muted-foreground">当前群聊</p>
            <p class="mt-0.5 font-medium">{{ groupName(editorChannelId) }}</p>
          </div>
        </section>
        <div class="flex flex-wrap gap-2"><YdButton variant="outline" @click="applyEditorPreset('review')">官网审核群</YdButton><YdButton variant="outline" @click="applyEditorPreset('community')">游戏交流群</YdButton></div>
        <PolicyFieldsForm
          :base-policy="defaultPolicy"
          :override="editorDraft"
          :ai-providers="aiProviders"
          :user-fetcher="fetchUserOptions"
          :user-labels="userLabelCache"
          :group-options="groupOptions"
          @update:override="editorDraft = $event"
        />
      </div>
    </YdDrawer>
  </div>
</template>
