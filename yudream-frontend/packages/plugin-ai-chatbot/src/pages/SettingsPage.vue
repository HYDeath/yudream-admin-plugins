<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { AiAgent, AiProviderOption, DecisionProviderOption, ConversationPolicy, GroupPolicy, Option, ParticipationPolicy } from '../types'
import {computed, onMounted, reactive, ref } from 'vue'
import { YdAction, YdAlert, YdButton, YdCollapsible, YdFormItem, YdIcon, YdInput, YdLoadingOverlay, YdNumberField, YdPageHeader, YdSelect, YdSwitch, YdTextarea, YdMultiSelect, YdSettingsLayout, YdSettingsSection } from '@yudream/components'
import { createAiChatbotApi } from '../api/ai-chatbot-api'
import { resolveGroupAgentCode, toGroupAgentOptions } from '../config/group-agent-options'
import ModelPolicyFields from '../components/ModelPolicyFields.vue'
import { copyModelPolicy, validateModelPolicy } from '../config/model-policy'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAiChatbotApi(props.sdk)
type PolicyForm = Omit<GroupPolicy, 'quietHoursStart' | 'quietHoursEnd'> & { quietHoursStart: string; quietHoursEnd: string }
const saving = ref(false)
const loading = ref(false)
const message = ref('')
const policies = ref<GroupPolicy[]>([])
const connections = ref<Option[]>([]), groups = ref<Option[]>([])
const agents = ref<AiAgent[]>([])
const aiProviders = ref<AiProviderOption[]>([])
const decisionProviders = ref<DecisionProviderOption[]>([])
const connectionIds = ref<string[]>([]), channelIds = ref<string[]>([])
const extraGroupId = ref('')
function protocolLabel(item: Option) {
  if (item.protocol === 'official') {
    return '官方 QQ'
  }
  if (item.protocol === 'milky') {
    return 'Milky'
  }
  return item.platform || '未知平台'
}
const connectionOptions = computed(() => connections.value.map(item => ({ label: `${item.name}（${protocolLabel(item)}）`, value: item.id })))
const groupOptions = computed(() => {
  const known = groups.value.map(item => ({ label: `${item.name}（${item.id}）`, value: item.id }))
  const knownIds = new Set(known.map(item => item.value))
  const extras = channelIds.value.filter(id => id && !knownIds.has(id)).map(id => ({ label: id, value: id }))
  return [...known, ...extras]
})
const agentOptions = computed(() => toGroupAgentOptions(agents.value))
function defaultParticipation(): ParticipationPolicy {
  return { providerUsage: 'chat', providerCode: '', modelCode: '', interests: '', probabilityMin: 0.15, probabilityMax: 0.45, contextCharBudget: 12000, fallbackToChatOnFailure: true }
}
function defaultConversation(): ConversationPolicy {
  return { mentionOnly: true, mode: 'MENTION', mergeWindowMillis: 1500, maxWaitMillis: 6000, decisionIntervalSeconds: 12, followUpSeconds: 90, maxReplyMessages: 3, replyIntervalMillis: 1000, contextCharBudget: 24000, providerCode: '', modelCode: '', participation: defaultParticipation(), protection: { enabled: false, protectGroupOwner: true, ownerUserIds: [], keywords: [] } }
}
const participationOptions = [
  { label: '自然参与：AI 结合群聊决定何时接话', value: 'NATURAL' },
  { label: '仅在明确 @ 时回复', value: 'MENTION' },
  { label: '概率参与：保留原来的随机触发', value: 'RANDOM' },
]
const decisionProviderOptions = computed(() => [{ label: '跟随对话模型 / 系统默认', value: '' }, ...decisionProviders.value.map(provider => ({ label: `${provider.name || provider.code}（${provider.usage === 'decision' ? 'Jev 判断' : '聊天兼容'}）`, value: `${provider.usage}|${provider.code}` }))])
const decisionModelOptions = computed(() => (decisionProviders.value.find(provider => provider.code === form.conversation.participation.providerCode && provider.usage === form.conversation.participation.providerUsage)?.models ?? []).map(model => ({ label: model.name || model.code, value: model.code })))
const selectedDecisionProvider = computed(() => form.conversation.participation.providerCode ? `${form.conversation.participation.providerUsage}|${form.conversation.participation.providerCode}` : '')
function selectDecisionProvider(value: unknown) {
  const selected = decisionProviders.value.find(provider => `${provider.usage}|${provider.code}` === value)
  form.conversation.participation.providerUsage = selected?.usage ?? 'chat'
  form.conversation.participation.providerCode = selected?.code ?? ''
  form.conversation.participation.modelCode = ''
}
const form = reactive<PolicyForm>({ connectionId: '', channelId: '', enabled: true, chatEnabled: true, randomProbability: 0.03, groupContextLimit: 80, personalContextLimit: 16, contextExpansionLimit: 12, cooldownSeconds: 30, hourlyReplyLimit: 30, quietHoursStart: '', quietHoursEnd: '', systemPrompt: '你是群里一起聊天的伙伴，跟上大家正在聊的话题，表达自然、简短，有需要时再提供帮助。', persona: '', randomToolCallingEnabled: false, longTermMemoryEnabled: false, semanticMemoryTopK: 5, agentCode: 'builtin-group-chatbot', providerCode: '', modelCode: '', profileProviderCode: '', profileModelCode: '', profileAnalysisMessageCount: 20, profileAutoAnalysisIntervalMinutes: 60, groupToolOpenAccess: true, mentionReplyInjection: '', allowUnboundReplies: true, chatModels: copyModelPolicy(), memoryModels: copyModelPolicy(), conversation: defaultConversation(), media: { recognizeImages: true, collectStickers: true, stickerReplies: true, imageSearch: false } })

function apply(policy: GroupPolicy) { Object.assign(form, policy, { chatModels: copyModelPolicy(policy.chatModels, policy.conversation?.providerCode, policy.conversation?.modelCode), memoryModels: copyModelPolicy(policy.memoryModels, policy.profileProviderCode || policy.conversation?.providerCode, policy.profileModelCode || policy.conversation?.modelCode), chatEnabled: policy.chatEnabled ?? true, quietHoursStart: policy.quietHoursStart ?? '', quietHoursEnd: policy.quietHoursEnd ?? '', allowUnboundReplies: policy.allowUnboundReplies ?? true, conversation: { ...defaultConversation(), ...policy.conversation, protection: { ...defaultConversation().protection, ...policy.conversation?.protection }, participation: { ...defaultParticipation(), ...policy.conversation?.participation } }, media: { ...(policy.media ?? { recognizeImages: true, collectStickers: true, stickerReplies: true, imageSearch: false }) } }) }
const protectionKeywords = computed({
  get: () => form.conversation.protection.keywords.join('\n'),
  set: (value: string) => { form.conversation.protection.keywords = value.split(/\r?\n/).map(word => word.trim()).filter(Boolean) },
})
const protectionOwners = computed({
  get: () => form.conversation.protection.ownerUserIds.join('\n'),
  set: (value: string) => { form.conversation.protection.ownerUserIds = value.split(/[\s,，]+/).filter(Boolean) },
})
async function loadPolicies() { loading.value = true; try { policies.value = await api.policies() } catch (error) { message.value = error instanceof Error ? error.message : '加载配置失败' } finally { loading.value = false } }
async function loadPolicy() { if (connectionIds.value.length !== 1 || channelIds.value.length !== 1) { message.value = '读取已有配置时请选择一个连接和一个群聊'; return } loading.value = true; try { apply(await api.policy(connectionIds.value[0], channelIds.value[0])); message.value = '' } catch (error) { message.value = error instanceof Error ? error.message : '读取群配置失败' } finally { loading.value = false } }
async function selectConfigured(policy: GroupPolicy) {
  connectionIds.value = [policy.connectionId]
  channelIds.value = [policy.channelId]
  apply(policy)
  try { groups.value = await api.groups(policy.connectionId); message.value = '' }
  catch (error) { message.value = error instanceof Error ? error.message : '加载群列表失败' }
}
async function loadGroups() { channelIds.value = []; extraGroupId.value = ''; groups.value = connectionIds.value.length === 1 ? await api.groups(connectionIds.value[0]) : [] }
function addExtraGroup() {
  const id = extraGroupId.value.trim()
  if (!id) return
  if (!channelIds.value.includes(id)) channelIds.value = [...channelIds.value, id]
  extraGroupId.value = ''
}
async function loadOptions() { const [connectionValues, agentValues, providerValues, decisionValues] = await Promise.all([api.connections(), api.agents(), api.aiProviders(), api.decisionProviders()]); connections.value = connectionValues; agents.value = agentValues; aiProviders.value = providerValues; decisionProviders.value = decisionValues; form.agentCode = resolveGroupAgentCode(agentOptions.value, form.agentCode) }
async function save() { if (saving.value || loading.value) return; saving.value = true; message.value = ''; try { validateModelPolicy(form.chatModels, '聊天模型：'); validateModelPolicy(form.memoryModels, '记忆整理模型：'); const policy = { ...form, conversation: { ...form.conversation, providerCode: form.chatModels.providerCode, modelCode: form.chatModels.modelCode }, quietHoursStart: form.quietHoursStart || null, quietHoursEnd: form.quietHoursEnd || null }; if (connectionIds.value.length && channelIds.value.length) await api.saveBatch(connectionIds.value, channelIds.value, policy); else apply(await api.save(policy)); await loadPolicies(); message.value = '已保存，下一条群消息立即按新策略处理。' } catch (error) { message.value = error instanceof Error ? error.message : '保存失败' } finally { saving.value = false } }
onMounted(async () => {
  try { await Promise.all([loadPolicies(), loadOptions()]) }
  catch (error) { message.value = error instanceof Error ? error.message : '加载系统目录失败' }
})
/** 设置页分区：单分区页保持统一骨架 */
const activeSection = ref('main')
const sectionList: { icon?: string, label: string, value: string }[] = [
  { label: "群聊策略", value: 'main' },
]
/** 已配置群聊折叠区：默认收起，点击已保存群可读回表单 */
const configuredOpen = ref(false)
</script>

<template>
  <div class="settings-page-shell">
  <YdPageHeader title="AI 群聊机器人配置" class="mb-0">
    <YdButton variant="outline" :loading="loading" @click="loadPolicies">刷新</YdButton>
    <YdButton :loading="saving" @click="save">保存配置</YdButton>
  </YdPageHeader>
  <YdLoadingOverlay :loading="loading">

  <YdSettingsLayout
    v-model="activeSection"
    :list="sectionList"
    surface
    scroll
    width-class="max-w-[880px]"
  >
    <template #main>
      <YdSettingsSection
        title="群聊策略"
        description="连接选择、回复策略与 AI 模型配置。"
      >

    <form class="grid max-w-4xl gap-4" @submit.prevent="save">
        <p v-if="message" class="rounded border px-3 py-2 text-sm">{{ message }}</p>
        <section class="grid gap-3 rounded border p-4">
          <h3>目标群聊</h3>
          <div class="grid grid-cols-1 gap-3 md:grid-cols-2"><label class="grid content-start min-w-0 gap-2">机器人连接（可多选）<YdMultiSelect v-model="connectionIds" :options="connectionOptions" placeholder="选择连接" class="w-full" @change="loadGroups" /></label><label class="grid content-start min-w-0 gap-2">群聊（可多选）<YdMultiSelect v-model="channelIds" :options="groupOptions" placeholder="选择群聊" class="w-full" :disabled="connectionIds.length !== 1" /><YdInput v-model="extraGroupId" class="w-full" placeholder="官方群 openid，回车添加" :disabled="connectionIds.length !== 1" @keydown.enter.prevent="addExtraGroup" /><span class="text-xs text-muted-foreground">官方 QQ 没有历史群列表，选项来自本进程收到过的群消息；已保存的群会保留，也可粘贴群 openid。</span></label></div>
          <div class="flex flex-wrap gap-2"><YdButton type="button" variant="outline" :loading="loading" @click="loadPolicy">读取此群配置</YdButton><label class="inline-flex items-center gap-2"><YdSwitch v-model="form.enabled" aria-label="启用机器人" /><span>启用机器人</span></label></div>
        </section>
        <section class="grid gap-3 rounded border p-4">
          <h3>群聊参与</h3>
          <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.chatEnabled" aria-label="启用 AI 聊天" /><span>启用 AI 聊天</span></label>
          <p class="text-xs text-muted-foreground">仅对所选群生效。关闭后停止自然接话、概率回复和 @ 聊天回复，生成中及分条发送中的后续回复也会停止。机器人总开关开启时，群上下文、表情收集、群长期记忆和成员画像仍按各自配置运行；明确的功能命令独立处理。</p>
          <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.conversation.mentionOnly" aria-label="仅 @ 时响应" /><span>仅 @ 时响应（省 token）</span></label>
          <p class="text-xs text-muted-foreground">默认开启：群里没有 @ 机器人的消息不调用任何模型，也不为 AI 保存、总结或提取；@ 别人、@全体、手打名字和仅引用机器人消息都不算。被 @ 时只带这条消息和该玩家最近与机器人的往来。固定指令不受影响。</p>
          <label class="grid content-start min-w-0 gap-2">参与方式（关闭「仅 @ 时响应」后生效）<YdSelect v-model="form.conversation.mode" :options="participationOptions" :disabled="form.conversation.mentionOnly" class="w-full" /></label>
          <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.allowUnboundReplies" aria-label="允许未绑定群友聊天" /><span>允许未绑定群友聊天</span></label>
          <p class="text-xs text-muted-foreground">需要自动接话时，先关闭「仅 @ 时响应」，再切换为自然参与或概率参与；这两种模式会持续收集并分析普通群聊，token 消耗明显增加。未绑定群友仅能普通聊天和使用获准的公开只读检索，不建立个人画像；游戏查询需启用游戏助手插件。</p>
          <YdAlert v-if="!form.conversation.mentionOnly && form.conversation.mode !== 'MENTION'" title="先听大家聊，再决定是否接话" description="自然参与模式会合并短时间内的发言，独立判断模型结合人格兴趣和群友反馈决定加入、接续、旁听或退场；兴趣匹配仍需考虑是否适合插话；无人接话时继续旁听，自动回复受冷却限制。回复模型负责正文、表情与工具，无需等待提问或 @。官方 QQ 需开通并实际推送全量群消息，插件无法获取未下发的普通群聊。" />
          <div class="grid grid-cols-1 gap-3 md:grid-cols-3">
            <label v-if="!form.conversation.mentionOnly && form.conversation.mode === 'RANDOM'" class="grid content-start min-w-0 gap-2">随机触发概率（0–1）<YdNumberField v-model="form.randomProbability" :min="0" :max="1" :step="0.01" class="w-full" /></label>
            <label class="grid content-start min-w-0 gap-2">自动接话冷却（秒）<YdNumberField v-model="form.cooldownSeconds" :min="1" :max="3600" class="w-full" /></label>
            <label class="grid content-start min-w-0 gap-2">每小时发送条数上限<YdNumberField v-model="form.hourlyReplyLimit" :min="1" :max="1000" class="w-full" /><span class="text-xs text-muted-foreground">新群默认 30 条，按实际发出的文字和图片计数，分条消息分别计入；达到上限后暂停发送。</span></label>
            <label class="grid content-start min-w-0 gap-2">消息合并等待（毫秒）<YdNumberField v-model="form.conversation.mergeWindowMillis" :min="0" :max="5000" :step="100" class="w-full min-w-0" /></label>
            <label class="grid content-start min-w-0 gap-2">最长合并等待（毫秒）<YdNumberField v-model="form.conversation.maxWaitMillis" :min="Math.max(1, form.conversation.mergeWindowMillis)" :max="15000" :step="500" class="w-full min-w-0" /></label>
            <label class="grid content-start min-w-0 gap-2">单轮最多发送条数<YdNumberField v-model="form.conversation.maxReplyMessages" :min="1" :max="5" class="w-full min-w-0" /><span class="text-xs text-muted-foreground">AI 可以少发或不发；拆开的图片也占用条数。</span></label>
            <label class="grid content-start min-w-0 gap-2">分条发送间隔（毫秒）<YdNumberField v-model="form.conversation.replyIntervalMillis" :min="0" :max="3000" :step="100" class="w-full min-w-0" /></label>
            <label class="grid content-start min-w-0 gap-2">聊天使用的 Agent<YdSelect v-model="form.agentCode" :options="agentOptions" placeholder="选择已发布 Agent" class="w-full" /></label>
            <YdFormItem class="md:col-span-3" label="聊天模型与回退" extra="内置编排用于自然接话与 @ 回复；自定义编排仅用于已绑定成员 @。接话判断仍可在下方单独选择低价模型。"><ModelPolicyFields v-model="form.chatModels" :providers="aiProviders" :disabled="saving || loading" default-label="系统 / Agent 默认模型" /></YdFormItem>
            <YdFormItem class="md:col-span-3" label="记忆整理模型与回退" extra="群长期知识、画像分析和群上下文摘要共用此独立列表，可选择低成本模型。"><ModelPolicyFields v-model="form.memoryModels" :providers="aiProviders" :disabled="saving || loading" /></YdFormItem>
            <label class="grid content-start min-w-0 gap-2">画像分析消息数<YdNumberField v-model="form.profileAnalysisMessageCount" :min="1" :max="200" class="w-full min-w-0" /><span class="text-xs text-muted-foreground">每次分析从互动记录与近一天消息库各随机抽取不超过该条数；一键分析全部时证据不足该条数的用户跳过</span></label>
            <label class="grid content-start min-w-0 gap-2">画像自动更新间隔（分钟）<YdNumberField v-model="form.profileAutoAnalysisIntervalMinutes" :min="0" :max="10080" class="w-full min-w-0" /><span class="text-xs text-muted-foreground">新配置默认 60 分钟，0 表示关闭。按群轮询已绑定成员，新增发言去重后达到门槛才更新；失败会延后重试，不影响聊天。</span></label>
          </div>
        </section>
        <section v-if="!form.conversation.mentionOnly && form.conversation.mode === 'NATURAL'" class="grid gap-3 rounded border p-4">
          <h3>人格兴趣与接话判断</h3>
          <p class="text-xs text-muted-foreground">判断模型只读取近期聊天、人格和真实互动反馈，不生成正文、不调用工具；通过后由回复模型处理聊天和工具。感兴趣按新的话题机会必参与，后续看有没有被接话；无人接、换话题或重复内容时退场，不靠机器人自己的发言延续窗口。</p>
          <div class="grid grid-cols-1 gap-3 md:grid-cols-2">
            <label class="grid content-start min-w-0 gap-2">接话判断供应商<YdSelect :model-value="selectedDecisionProvider" :options="decisionProviderOptions" class="w-full" @change="selectDecisionProvider" /></label>
            <label class="grid content-start min-w-0 gap-2">接话判断模型<YdSelect v-model="form.conversation.participation.modelCode" :options="decisionModelOptions" :disabled="!form.conversation.participation.providerCode" placeholder="选择 Jev 或低价聊天模型" class="w-full" /><span class="text-xs text-muted-foreground">使用系统目录中的 Jev 原生端点或聊天兼容端点；未指定时跟随对话模型。新消息后的草稿核对也使用此模型。</span></label>
            <label class="grid content-start min-w-0 gap-2">普通话题机会概率下限（0–1）<YdNumberField v-model="form.conversation.participation.probabilityMin" :min="0" :max="form.conversation.participation.probabilityMax" :step="0.01" class="w-full" /></label>
            <label class="grid content-start min-w-0 gap-2">普通话题机会概率上限（0–1）<YdNumberField v-model="form.conversation.participation.probabilityMax" :min="form.conversation.participation.probabilityMin" :max="1" :step="0.01" class="w-full" /></label>
            <label class="grid content-start min-w-0 gap-2">判断上下文字符预算<YdNumberField v-model="form.conversation.participation.contextCharBudget" :min="4000" :max="30000" :step="1000" class="w-full" /></label>
            <label v-if="form.conversation.participation.providerUsage === 'decision'" class="grid content-start min-w-0 gap-2"><span class="inline-flex items-center gap-2"><YdSwitch v-model="form.conversation.participation.fallbackToChatOnFailure" aria-label="Jev 不可用时使用聊天模型判断" />Jev 不可用时使用聊天模型判断</span><span class="text-xs text-muted-foreground">默认开启。Jev 返回 502、503、504 或地区限制 451 后，改用本群回复模型完成相同判断，会产生该模型的调用；未指定回复模型时使用系统默认。接话与草稿核对均适用，回退过程可在触发详情查看。认证、余额和配置错误仍报错。</span></label>
          </div>
          <p class="text-xs text-muted-foreground">新配置默认 15%–45%，已有保存值继续生效。人格未感兴趣的话题，在所选范围内为每次新机会随机生成概率并只抽取一次；取消后恢复复用原抽样，生成前不再次判断参与意愿；群友接话或连续无人接会调整参与意愿，并逐渐回到中性。直接接续不再抽概率。静默时段、每小时发送上限与重复保护始终有效。</p>
          <section class="grid min-w-0 gap-3 rounded border p-4">
            <h3>触发保护</h3>
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.conversation.protection.enabled" aria-label="启用触发保护" /><span>启用触发保护</span></label>
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.conversation.protection.protectGroupOwner" aria-label="保护群主提及" /><span>非群主 @ 群主时保持静默</span></label>
            <label class="grid min-w-0 gap-2">保护关键词<YdTextarea v-model="protectionKeywords" :rows="3" placeholder="每行一个称呼或关键词，由本群管理员配置" /></label>
            <label class="grid min-w-0 gap-2">群主成员标识（可选）<YdTextarea v-model="protectionOwners" :rows="2" placeholder="每行一个当前连接、当前群中的成员 ID" /></label>
            <p class="text-xs text-muted-foreground">仅群主本人豁免。优先使用平台返回的群主身份；平台未提供身份时，可填写确认过的群主成员标识。称呼、昵称和文字自称不能获得豁免。命中后不调用聊天、判断或识图模型，不进入聊天记忆；审计留存继续保留。</p>
          </section>
          <label class="grid content-start min-w-0 gap-2">人格兴趣补充<YdTextarea v-model="form.conversation.participation.interests" :rows="3" placeholder="可留空，从下方人设判断。例：热衷 Minecraft 建筑和游戏梗；不太关注体育。" /></label>
        </section>
        <section class="grid gap-3 rounded border p-4">
          <h3>图片与表情</h3>
          <div class="grid gap-3 md:grid-cols-2">
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.media.recognizeImages" aria-label="识别收到的图片和 GIF" /><span>识别收到的图片和 GIF</span></label>
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.media.collectStickers" aria-label="自动筛选并收集本群表情包" /><span>自动筛选并收集本群表情包</span></label>
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.media.stickerReplies" aria-label="允许 AI 按语境自动发表情" /><span>允许 AI 按语境自动发表情</span></label>
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.media.imageSearch" aria-label="允许搜索并发送公开图片" /><span>允许搜索并发送公开图片</span></label>
          </div>
          <p class="text-xs text-muted-foreground">先在「媒体设置」启用系统视觉模型。自动收集独立于回复和本群识图开关，会遍历每条收到的图片与 GIF，结合当前文字和最近同群聊天生成标签；仅低风险表情自动入库启用，风险、非表情或无法可靠判断时自动舍弃。每次触发回复时会预选本群可用表情，AI 可直接挑选相关的一张，近期发过的表情暂不重复推荐；自然参与和概率参与均遵守群策略；识别结果进入群上下文，AI 可用表情单独接话。</p>
        </section>
        <section class="grid gap-3 rounded border p-4">
          <h3>上下文与人设</h3>
          <div class="grid grid-cols-1 gap-3 md:grid-cols-2">
            <label class="grid content-start min-w-0 gap-2">近期群聊上下文条数<YdNumberField v-model="form.groupContextLimit" :min="1" :max="200" class="w-full min-w-0" /></label>
            <label class="grid content-start min-w-0 gap-2">上下文字符预算<YdNumberField v-model="form.conversation.contextCharBudget" :min="4000" :max="60000" :step="1000" class="w-full min-w-0" /></label>
            <label class="grid content-start min-w-0 gap-2">静默开始（HH:mm）<YdInput v-model="form.quietHoursStart" placeholder="22:30" /></label>
            <label class="grid content-start min-w-0 gap-2">静默结束（HH:mm）<YdInput v-model="form.quietHoursEnd" placeholder="08:00" /></label>
          </div>
          <p class="text-xs text-muted-foreground">近期时间线最多保留 200 条，按字符预算优先提供最近消息，较早内容结合「群长期记忆」召回。当前群的所有参与者共用时间线，其他连接和群聊的内容不会混入。</p>
          <label class="grid content-start min-w-0 gap-2">群规则与聊天风格<YdTextarea v-model="form.systemPrompt" :rows="3" /></label>
          <label class="grid content-start min-w-0 gap-2">人设<YdTextarea v-model="form.persona" :rows="3" placeholder="例如：常玩 Minecraft，偶尔吐槽，喜欢接梗；不必给每个人提供建议。" /></label>
          <label class="grid content-start min-w-0 gap-2">@ 回复追加要求<YdTextarea v-model="form.mentionReplyInjection" :rows="2" placeholder="仅在群友明确 @ 时追加，例如：需要查证的项目问题先查知识库。" /></label>
        </section>
        <section class="grid gap-3 rounded border p-4">
          <h3>工具调用与长期记忆</h3>
          <div class="flex flex-wrap gap-4">
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.groupToolOpenAccess" aria-label="自动接入公开搜索、网页和 Wiki" /><span>自动接入公开搜索、网页和 Wiki</span></label>
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.randomToolCallingEnabled" aria-label="自主参与时允许其他群内只读工具" /><span>自主参与时允许其他群内只读工具</span></label>
            <label class="inline-flex items-center gap-2"><YdSwitch v-model="form.longTermMemoryEnabled" aria-label="启用长期向量记忆" /><span>启用长期向量记忆</span></label>
          </div>
          <p class="text-xs text-muted-foreground">公开检索默认开启，自然参与、概率参与和未绑定群友均可按需搜索、读取链接；关闭后这些场景不再注入网页、Wiki 与游戏查询工具。表情可按媒体开关检索，不需要先进入工具分支。已绑定用户明确 @ 时按所选 Agent 和本人权限执行。系统 AI 工具总开关、对应工具模块与网页渲染服务仍须可用；模型决定是否调用，不会每条消息都联网。</p>
          <label class="grid max-w-xs gap-2">记忆召回条数<YdNumberField v-model="form.semanticMemoryTopK" :min="1" :max="20" class="w-full min-w-0" /></label>
        </section>
      </form>
      <section class="grid gap-3 rounded border p-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <h3>已配置群聊</h3>
          <YdButton type="button" size="sm" variant="outline" @click="configuredOpen = !configuredOpen">
            {{ configuredOpen ? '收起' : '展开' }}<YdIcon :name="configuredOpen ? 'i-ri:arrow-up-s-line' : 'i-ri:arrow-down-s-line'" />
          </YdButton>
        </div>
        <YdCollapsible v-model="configuredOpen">
          <div class="grid content-start min-w-0 gap-2">
            <YdAction v-for="item in policies" :key="`${item.connectionId}:${item.channelId}`" type="button" class="rounded border px-3 py-2 text-left" @click="selectConfigured(item)">
              <span class="block text-sm">{{ item.connectionId }} / {{ item.channelId }}</span>
              <span class="block text-xs text-muted-foreground">{{ item.enabled ? '机器人已启用' : '机器人已停用' }}，{{ item.chatEnabled === false ? 'AI 聊天已关闭' : 'AI 聊天已开启' }}，{{ (item.conversation?.mentionOnly !== false || !item.conversation.mode || item.conversation.mode === 'MENTION') ? '仅 @ 回复' : item.conversation?.mode === 'RANDOM' ? '概率参与' : '自然参与' }}</span>
            </YdAction>
            <span v-if="!policies.length" class="text-sm text-muted-foreground">尚未保存任何群配置。</span>
          </div>
        </YdCollapsible>
      </section>
      </YdSettingsSection>
    </template>
  </YdSettingsLayout>
  </YdLoadingOverlay>
</div>

</template>
