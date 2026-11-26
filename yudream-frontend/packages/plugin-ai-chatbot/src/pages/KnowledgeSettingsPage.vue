<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AiProviderOption, Option } from '../types'
import type { KnowledgeGroupSettings, KnowledgeIndexSettings, KnowledgeIndexStatus, KnowledgeSourceStatus, KnowledgeStatus, KnowledgeTrendSettings } from '../api/knowledge-api'
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { YdAlert, YdButton, YdEmpty, YdForm, YdFormItem, YdInput, YdLoadingOverlay, YdNumberField, YdPageHeader, YdResult, YdSelect, YdSettingsLayout, YdSettingsSection, YdSwitch, YdTag, useYdToast } from '@yudream/components'
import { createKnowledgeApi, sourceOptions } from '../api/knowledge-api'
import { formatDateTime } from '../utils/format'
import ModelPolicyFields from '../components/ModelPolicyFields.vue'
import { copyModelPolicy, validateModelPolicy } from '../config/model-policy'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createKnowledgeApi(props.sdk), toast = useYdToast()
const active = ref('groups'), loading = ref(true), saving = ref(false), submitting = ref(false), groupLoading = ref(false), error = ref(''), groupError = ref('')
const connections = ref<Option[]>([]), groups = ref<Option[]>([]), providers = ref<AiProviderOption[]>([])
const connectionId = ref(''), channelId = ref('')
const connectionOptions = computed(() => connections.value.map(row => ({ label: row.name, value: row.id })))
const groupOptions = computed(() => groups.value.map(row => ({ label: `${row.name}（${row.id}）`, value: row.id })))
const sections = [{ label: '群消息整理', value: 'groups' }, { label: '公共热梗采集', value: 'trends' }, { label: '图谱与向量检索', value: 'indexes' }]
const group = reactive<KnowledgeGroupSettings>({ connectionId: '', channelId: '', enabled: true, autoExtract: true, intervalMinutes: 10, batchSize: 40, recallLimit: 8 })
const trends = reactive<KnowledgeTrendSettings>({ enabled: true, sources: ['weibo', 'tieba', 'douyin', 'bilibili'], intervalHours: 6, dailyLimit: 20, enrichWeb: true, searchEndpoint: '', providerCode: '', modelCode: '', models: copyModelPolicy() })
const indexes = reactive<KnowledgeIndexSettings>({ graphEnabled: true, vectorEnabled: true, providerCode: '', modelCode: '' })
const indexStatus = ref<KnowledgeIndexStatus | null>(null)
const embeddingOptions = computed(() => [{ label: '宿主首个可用向量模型', value: '' }, ...(indexStatus.value?.models || []).map(model => ({ label: `${model.providerName} · ${model.modelName}`, value: JSON.stringify([model.providerCode, model.modelCode]) }))])
const embedding = computed({ get: () => indexes.providerCode ? JSON.stringify([indexes.providerCode, indexes.modelCode]) : '', set: (value: string) => { const [provider, model] = value ? JSON.parse(value) as string[] : ['', '']; indexes.providerCode = provider || ''; indexes.modelCode = model || '' } })
const groupStatus = ref<KnowledgeStatus | null>(null), trendStatus = ref<KnowledgeStatus | null>(null), sources = ref<KnowledgeSourceStatus[]>([])
let catalogRequest = 0, groupRequest = 0, statusRequest = 0, disposed = false
let timer: ReturnType<typeof setTimeout> | undefined
const causeText = (cause: unknown) => cause instanceof Error ? cause.message : '请求失败，请稍后重试'
const sourceName = (code: string) => sourceOptions.find(row => row.value === code)?.label || code
async function load() {
  loading.value = true; error.value = ''
  try {
    const [configuration, availableConnections, availableProviders, statuses, status, indexConfiguration, indexState] = await Promise.all([api.trendSettings(), api.connections(), api.providers(), api.sources(), api.status('', ''), api.indexSettings(), api.indexStatus()])
    if (disposed) return
    Object.assign(trends, configuration, { models: copyModelPolicy(configuration.models, configuration.providerCode, configuration.modelCode) }); connections.value = availableConnections; providers.value = availableProviders; sources.value = statuses; trendStatus.value = status
    Object.assign(indexes, indexConfiguration); indexStatus.value = indexState
    scheduleStatus()
  }
  catch (cause) { if (!disposed) error.value = causeText(cause) }
  finally { if (!disposed) loading.value = false }
}
watch(connectionId, async value => {
  const request = ++catalogRequest; ++groupRequest; channelId.value = ''; groups.value = []; groupStatus.value = null; groupError.value = ''
  if (!value) return
  try { const available = await api.groups(value); if (request === catalogRequest && !disposed) groups.value = available }
  catch (cause) { if (request === catalogRequest && !disposed) groupError.value = causeText(cause) }
})
watch(channelId, loadGroup)
async function loadGroup() {
  const request = ++groupRequest
  groupStatus.value = null; groupError.value = ''; if (!channelId.value || !connectionId.value) { groupLoading.value = false; return }
  groupLoading.value = true
  try {
    const [settings, status] = await Promise.all([api.groupSettings(connectionId.value, channelId.value), api.status(connectionId.value, channelId.value)])
    if (request === groupRequest && !disposed) { Object.assign(group, settings); groupStatus.value = status; scheduleStatus() }
  }
  catch (cause) { if (request === groupRequest) groupError.value = causeText(cause) }
  finally { if (request === groupRequest) groupLoading.value = false }
}
async function save() {
  if (saving.value || loading.value || error.value || (active.value === 'groups' && (!channelId.value || groupLoading.value || groupError.value))) return
  saving.value = true
  try {
    if (active.value === 'groups') Object.assign(group, await api.saveGroupSettings({ ...group }))
    else if (active.value === 'trends') {
      validateModelPolicy(trends.models, '公共热梗整理：')
      Object.assign(trends, await api.saveTrendSettings({ ...trends, providerCode: trends.models.providerCode, modelCode: trends.models.modelCode, sources: [...trends.sources] }))
    }
    else Object.assign(indexes, await api.saveIndexSettings({ ...indexes }))
    toast.success('设置已保存')
  }
  catch (cause) { toast.error(causeText(cause)) }
  finally { saving.value = false }
}
async function run(publicLibrary: boolean) {
  if (submitting.value) return
  submitting.value = true
  const connection = connectionId.value, channel = channelId.value
  try {
    const status = publicLibrary ? await api.collect() : await api.extract(connection, channel)
    if (disposed) return
    if (publicLibrary) trendStatus.value = status
    else if (connection === connectionId.value && channel === channelId.value) groupStatus.value = status
    toast.success('后台任务已提交'); scheduleStatus()
  }
  catch (cause) { toast.error(causeText(cause)) }
  finally { submitting.value = false }
}
function scheduleStatus() {
  if (timer) clearTimeout(timer)
  if (!disposed && (groupStatus.value?.running || trendStatus.value?.running || indexStatus.value?.running)) timer = setTimeout(updateStatus, 3000)
}
async function rebuildIndexes() {
  if (submitting.value) return
  submitting.value = true
  try { indexStatus.value = await api.rebuildIndexes(); toast.success('已提交索引重建'); scheduleStatus() }
  catch (cause) { toast.error(causeText(cause)) }
  finally { submitting.value = false }
}
async function updateStatus() {
  const request = ++statusRequest, connection = connectionId.value, channel = channelId.value
  try {
    const [status, sourceRows, groupJob, indexState] = await Promise.all([api.status('', ''), api.sources(), channel ? api.status(connection, channel) : Promise.resolve(null), api.indexStatus()])
    if (disposed || request !== statusRequest) return
    trendStatus.value = status; sources.value = sourceRows
    indexStatus.value = indexState
    if (connection === connectionId.value && channel === channelId.value) groupStatus.value = groupJob
  }
  catch (cause) { if (!disposed) toast.error(causeText(cause)) }
  finally { scheduleStatus() }
}
onMounted(load)
onUnmounted(() => { disposed = true; catalogRequest++; groupRequest++; statusRequest++; if (timer) clearTimeout(timer) })
</script>

<template>
  <div class="flex h-full min-h-0 flex-col gap-4 overflow-hidden">
    <YdPageHeader title="知识采集与整理" description="群消息自动形成长期记忆，Java 内置采集器定时补充公共网络梗。">
      <YdButton :loading="saving" :disabled="loading || !!error || (active === 'groups' && (!channelId || groupLoading || !!groupError))" @click="save">保存设置</YdButton>
    </YdPageHeader>
    <YdResult v-if="error" status="error" title="读取失败" :description="error"><template #extra><YdButton @click="load">重试</YdButton></template></YdResult>
    <YdLoadingOverlay v-else :loading="loading" class="min-h-0 flex-1">
      <YdSettingsLayout v-model="active" :list="sections" surface scroll width-class="max-w-[900px]">
        <template #groups>
          <YdSettingsSection title="群消息整理" description="默认记录所有发言者的消息，包括未绑定系统账号的群友。达到批量数或等待间隔后异步整理。">
            <YdForm :model="group" layout="vertical">
              <div class="grid gap-4 md:grid-cols-2">
                <YdFormItem label="机器人连接"><YdSelect v-model="connectionId" :options="connectionOptions" :disabled="saving" placeholder="选择连接" /></YdFormItem>
                <YdFormItem label="群聊"><YdSelect v-model="channelId" :options="groupOptions" :disabled="!connectionId || saving" placeholder="选择群聊" /></YdFormItem>
              </div>
              <YdResult v-if="groupError" status="error" title="群设置读取失败" :description="groupError"><template #extra><YdButton @click="loadGroup">重试</YdButton></template></YdResult>
              <YdEmpty v-else-if="!channelId" title="请选择要配置的群聊" />
              <YdLoadingOverlay v-else :loading="groupLoading">
                <YdFormItem label="启用本群记忆" extra="控制消息记录、自动整理与本群记忆检索。"><YdSwitch v-model="group.enabled" :disabled="saving" aria-label="启用本群记忆" /></YdFormItem>
                <YdFormItem label="自动整理消息"><YdSwitch v-model="group.autoExtract" :disabled="saving || !group.enabled" aria-label="自动整理消息" /></YdFormItem>
                <div class="grid gap-4 md:grid-cols-3">
                  <YdFormItem label="最长等待（分钟）"><YdNumberField v-model="group.intervalMinutes" :min="1" :max="1440" :disabled="saving" /></YdFormItem>
                  <YdFormItem label="每批消息数"><YdNumberField v-model="group.batchSize" :min="1" :max="100" :disabled="saving" /></YdFormItem>
                  <YdFormItem label="回答召回条数"><YdNumberField v-model="group.recallLimit" :min="1" :max="20" :disabled="saving" /></YdFormItem>
                </div>
                <YdAlert title="有依据地记忆" description="使用「群聊配置」中独立设置的记忆整理模型和回退列表，可选低成本模型；不跟随聊天模型。性格观察、身份声明及证据不足的内容进入待确认；不同断言保留为冲突。人工修正默认锁定，删除默认阻止自动重建。缓冲最多 500 条未整理消息，超量丢弃数会在下面显示。" />
                <div v-if="groupStatus" class="mt-4 grid gap-2 text-sm">
                  <p>待整理 {{ groupStatus.pending }} 条 · 累计处理 {{ groupStatus.processed }} 条 · 缓冲溢出 {{ groupStatus.dropped }} 条</p>
                  <p>最近成功：{{ groupStatus.lastSuccessAt ? formatDateTime(groupStatus.lastSuccessAt) : '尚未整理' }}</p>
                  <p v-if="groupStatus.lastSuccessAt && !groupStatus.error">最近一批更新 {{ groupStatus.lastLearned }} 条记忆；没有长期事实时不会强行生成条目。</p>
                  <p v-if="groupStatus.lastRejected">最近一批跳过 {{ groupStatus.lastRejected }} 条修正后仍缺少有效依据的断言，其他条目已处理。</p>
                  <p v-if="groupStatus.nextRetryAt">连续失败 {{ groupStatus.consecutiveFailures }} 次，预计 {{ formatDateTime(groupStatus.nextRetryAt) }} 自动重试。消息仍留在待整理缓冲中，也可立即重试。</p>
                  <YdAlert v-if="groupStatus.error" variant="destructive" title="最近整理失败" :description="groupStatus.error" />
                  <YdButton variant="outline" :loading="submitting || groupStatus.running" :disabled="!group.enabled || groupLoading || !groupStatus.pending || saving" @click="run(false)">立即整理已记录消息</YdButton>
                </div>
              </YdLoadingOverlay>
            </YdForm>
          </YdSettingsSection>
        </template>
        <template #trends>
          <YdSettingsSection title="公共热梗采集" description="由插件直接访问来源，统一更新公共库，聊天时按需检索。">
            <YdForm :model="trends" layout="vertical">
              <YdFormItem label="启用定时采集"><YdSwitch v-model="trends.enabled" :disabled="saving" aria-label="启用定时热梗采集" /></YdFormItem>
              <YdFormItem label="采集来源"><YdSelect v-model="trends.sources" multiple :options="sourceOptions" :disabled="saving" /></YdFormItem>
              <div class="grid gap-4 md:grid-cols-2">
                <YdFormItem label="采集间隔（小时）"><YdNumberField v-model="trends.intervalHours" :min="1" :max="168" :disabled="saving" /></YdFormItem>
                <YdFormItem label="每日候选处理上限" extra="按 UTC 日期累计，失败尝试也计入额度。每轮最多处理 5 个新候选。"><YdNumberField v-model="trends.dailyLimit" :min="1" :max="200" :disabled="saving" /></YdFormItem>
              </div>
              <YdFormItem label="公共热梗整理模型与回退" extra="热榜筛选与知识提取共用此独立列表，可选择低成本模型。"><ModelPolicyFields v-model="trends.models" :providers="providers" :disabled="saving || loading" /></YdFormItem>
              <YdFormItem label="补充网页解释与出处"><YdSwitch v-model="trends.enrichWeb" :disabled="saving" aria-label="补充网页解释与出处" /></YdFormItem>
              <YdFormItem label="可选 SearXNG 公网地址" extra="留空使用内置的公开搜索入口；填写时实例需开启 JSON 和 general 分类。来源网站可能返回验证码、限流或无正文，这些条目会等待人工补充。"><YdInput v-model="trends.searchEndpoint" :disabled="saving" placeholder="留空即可使用内置采集" /></YdFormItem>
              <YdAlert title="采集与可信程度" description="先筛选梗和流行表达，再从可访问原文提取含义。只有多来源支持的高可信条目可自动参与回答；仅有标题或单一来源的条目进入待确认。" />
              <div v-if="trendStatus" class="mt-4 grid gap-2 text-sm">
                <p>累计处理 {{ trendStatus.processed }} 个候选 · 最近成功：{{ trendStatus.lastSuccessAt ? formatDateTime(trendStatus.lastSuccessAt) : '尚未采集' }}</p>
                <YdAlert v-if="trendStatus.error" variant="destructive" title="最近采集结果" :description="trendStatus.error" />
                <p v-if="trendStatus.nextRetryAt" class="text-sm text-muted-foreground">连续失败 {{ trendStatus.consecutiveFailures }} 次，预计 {{ formatDateTime(trendStatus.nextRetryAt) }} 自动重试。</p>
                <p v-if="trendStatus.lastRejected" class="text-sm text-muted-foreground">最近一批跳过 {{ trendStatus.lastRejected }} 条缺少有效依据的断言。</p>
                <div class="flex flex-wrap gap-2"><YdButton variant="outline" :loading="submitting || trendStatus.running" :disabled="!trends.enabled || saving" @click="run(true)">立即采集</YdButton><YdButton variant="outline" @click="updateStatus">查看运行状态</YdButton></div>
              </div>
            </YdForm>
            <section class="mt-5 grid gap-3" aria-label="各来源采集状态">
              <article v-for="item in sources" :key="item.source" class="grid gap-1 rounded border p-3 text-sm">
                <div class="flex flex-wrap items-center justify-between gap-2"><h3 class="font-medium">{{ sourceName(item.source) }}</h3><YdTag :variant="item.error ? 'secondary' : 'default'">{{ item.error ? '最近失败' : item.lastSuccessAt ? `最近获取 ${item.count} 条` : '尚未采集' }}</YdTag></div>
                <p class="text-muted-foreground">最近尝试：{{ item.lastAttemptAt ? formatDateTime(item.lastAttemptAt) : '—' }} · 最近成功：{{ item.lastSuccessAt ? formatDateTime(item.lastSuccessAt) : '—' }}</p>
                <p v-if="item.error" class="break-words">{{ item.error }}</p>
              </article>
            </section>
          </YdSettingsSection>
        </template>
        <template #indexes>
          <YdSettingsSection title="图谱与向量检索" description="使用系统 Neo4j 保存对象关系，通过向量找到相关记忆，再沿关系补充上下文。">
            <YdForm :model="indexes" layout="vertical">
              <YdFormItem label="启用三元组图谱" extra="将有效记忆投影为对象、关系和对象或属性值；自由名称无需绑定系统实体。"><YdSwitch v-model="indexes.graphEnabled" :disabled="saving" aria-label="启用三元组图谱" /></YdFormItem>
              <YdFormItem label="启用向量召回" extra="语义接近、没有共同关键词的问法也能找到相关记忆。"><YdSwitch v-model="indexes.vectorEnabled" :disabled="saving" aria-label="启用向量召回" /></YdFormItem>
              <YdFormItem label="向量模型" extra="来自系统 AI 的 Embedding 端点，修改模型后会重新建立索引。"><YdSelect v-model="embedding" :options="embeddingOptions" :disabled="saving || !indexes.vectorEnabled" /></YdFormItem>
              <YdAlert title="记忆范围与人工修正" description="各群和公共库独立索引，待确认与冲突条目不参与回答。保存、修正或删除后，后台在一分钟内尝试同步索引；回答始终核对最新记忆。能力不可用时继续使用对象、别称和关键词检索。" />
              <div v-if="indexStatus" class="mt-4 grid gap-3 text-sm">
                <p><YdTag :variant="indexStatus.graphAvailable ? 'default' : 'secondary'">{{ indexStatus.graphAvailable ? '图表绑定可用' : '图表绑定不可用' }}</YdTag> {{ indexStatus.graphMessage }}</p>
                <p><YdTag :variant="indexStatus.vectorAvailable ? 'default' : 'secondary'">{{ indexStatus.vectorAvailable ? '向量配置可用' : '向量配置不可用' }}</YdTag> {{ indexStatus.vectorMessage }}</p>
                <p class="text-muted-foreground">图谱需要在系统中为本插件授权唯一的活动图表；向量需要启用 Neo4j、AI 并配置 Embedding 模型。</p>
                <p>待同步范围 {{ indexStatus.pendingScopes }} 个 · 最近同步提交：{{ indexStatus.lastSuccessAt ? formatDateTime(indexStatus.lastSuccessAt) : '尚未提交' }}</p>
                <p class="text-muted-foreground">向量配置可用与提交完成不代表数据库写入验收；系统接口未返回逐条写入确认，实际效果以聊天召回为准。</p>
                <YdAlert v-if="indexStatus.error" variant="destructive" title="最近索引结果" :description="indexStatus.error" />
                <div class="flex flex-wrap gap-2"><YdButton variant="outline" :loading="submitting || indexStatus.running" :disabled="saving" @click="rebuildIndexes">重建索引</YdButton><YdButton variant="outline" @click="updateStatus">查看运行状态</YdButton></div>
              </div>
            </YdForm>
          </YdSettingsSection>
        </template>
      </YdSettingsLayout>
    </YdLoadingOverlay>
  </div>
</template>
