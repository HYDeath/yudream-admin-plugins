<script setup lang="ts">
import {
  YdAlert,
  YdSettingsLayout,
  YdSettingsSection,
  YdButton,
  YdInput,
  YdLoadingOverlay,
  YdNumberField,
  YdPageHeader,
  YdSelect,
  YdSwitch,
  YdTextarea,
  useYdToast,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onMounted, ref } from 'vue'
import { createQqRobotApi } from '../api/qqrobot-api'
import { emptyBindSettings, type BindSettings, type GroupLeaveRecord, type LinkGuard, type UnionProbe } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createQqRobotApi(props.sdk)
const toast = useYdToast()
const loading = ref(true)
const saving = ref(false)
const loaded = ref(false)
const loadError = ref('')
const draft = ref<BindSettings>(emptyBindSettings())
const commandDraft = ref('')
const activeAnchor = ref('mode')

const anchors = [
  { value: 'mode', label: '绑定模式' },
  { value: 'code', label: '验证码' },
  { value: 'message', label: '消息模板' },
  { value: 'event', label: '联动事件' },
  { value: 'entry', label: '入群才能进服' },
  { value: 'leave', label: '退群处理' },
  { value: 'link', label: '官网验证码' },
  { value: 'card', label: '群名片更改' },
]
const modeOptions = [
  { label: '双向验证', value: 'dual' },
  { label: '社交平台信任模式', value: 'trust' },
]
const charsetOptions = [
  { label: '纯数字 (0-9)', value: 'numeric' },
  { label: '字母数字', value: 'alnum' },
]

async function load() {
  loading.value = true
  loaded.value = false
  loadError.value = ''
  try {
    draft.value = await api.bindSettings()
    loaded.value = true
  }
  catch (error) {
    loadError.value = String((error as Error)?.message ?? '加载绑定设置失败')
    toast.error(loadError.value)
  }
  finally {
    loading.value = false
  }
}

async function save() {
  if (!loaded.value || loading.value || saving.value) return
  saving.value = true
  try {
    draft.value = await api.saveBindSettings(draft.value)
    toast.success('绑定设置已保存')
  }
  catch (error) {
    const reply = (error as { response?: { data?: { message?: string } } })?.response?.data?.message
    toast.error(String(reply ?? (error as Error)?.message ?? '保存失败'))
  }
  finally {
    saving.value = false
  }
}

const serverRows = ref<{ label: string, value: string }[]>([])
const forcedOptions = computed(() => {
  const options = new Map(serverRows.value.map(row => [row.value, row]))
  for (const id of draft.value.forcedServers) {
    if (!options.has(id)) options.set(id, { value: id, label: id + '（已配置）' })
  }
  return [...options.values()]
})

async function loadServers() {
  try {
    const data = await api.servers()
    serverRows.value = data.servers.map(row => ({ label: row.name || row.id, value: row.id }))
  } catch {
    toast.error('服务器列表读取失败，请重新加载')
  }
}

function addCommand() {
  const value = commandDraft.value.trim()
  if (!value)
    return
  draft.value.bindSuccessCommands = [...draft.value.bindSuccessCommands, value].slice(0, 20)
  commandDraft.value = ''
}

function removeCommand(command: string) {
  draft.value.bindSuccessCommands = draft.value.bindSuccessCommands.filter(item => item !== command)
}

function setIgnoredPermissionGroups(value: string) {
  draft.value.ignoredPermissionGroups = value.split(/[\n,，]/).map(item => item.trim()).filter(Boolean)
}


const messageFields = computed(() => [
  { key: 'unboundKickMessage', label: '未绑定账号踢出消息', hint: '进服被拦时看到；可用 #code 指定验证码位置' },
  { key: 'bindSuccessMessage', label: '绑定成功消息', hint: '群里兑换成功与进服后的提示' },
  { key: 'bindFailMessage', label: '绑定失败消息', hint: '验证码错误、已过期或超出账号上限' },
  { key: 'unbindSuccessMessage', label: '解绑成功消息', hint: '允许解绑时生效' },
  { key: 'unbindFailMessage', label: '解绑失败消息', hint: '未绑定或参数错误' },
] as const)

const unlinkedOptions = [
  { label: '照常进服', value: 'allow' },
  { label: '宽限到指定日期', value: 'until' },
  { label: '立即限制', value: 'block' },
]
const leaveOptions = [
  { label: '只通知，不停用', value: 'notify' },
  { label: '停用游戏登录', value: 'lock' },
  { label: '不处理', value: 'off' },
]
const leaves = ref<GroupLeaveRecord[]>([])
const leavesLoading = ref(false)
const leavesError = ref('')

function leaveState(row: GroupLeaveRecord) {
  if (row.state === 'cancelled') return row.reason === 'disabled' ? '已取消（处理已关闭）' : row.reason === 'rejoined' ? '已取消（重新入群）' : '已取消（在群里发言）'
  return ({
    waiting: '等待中',
    notified: '只通知，未停用',
    locked: '已停用',
    partial: '部分停用失败',
    unlinked: '未关联官网账号',
    'other-group': '仍在其他群，未处理',
    failed: '查询失败，未停用',
  } as Record<string, string>)[row.state] ?? row.state
}

async function loadLeaves() {
  leavesLoading.value = true
  leavesError.value = ''
  try {
    leaves.value = (await api.groupLeaves()).records
  }
  catch (error) {
    leavesError.value = String((error as Error)?.message ?? '退群记录读取失败')
  }
  finally {
    leavesLoading.value = false
  }
}

const guard = ref<LinkGuard | null>(null)
const probe = ref<UnionProbe | null>(null)
const linkBusy = ref(false)
async function linkCall(call: () => Promise<void>) {
  if (linkBusy.value) return
  linkBusy.value = true
  try { await call() }
  catch (error) { toast.error(String((error as Error)?.message ?? '操作失败')) }
  finally { linkBusy.value = false }
}
const loadLink = () => linkCall(async () => { [guard.value, probe.value] = await Promise.all([api.linkGuard(), api.unionProbe()]) })
const resetGuard = () => linkCall(async () => { guard.value = await api.resetLinkGuard(); toast.success('错误次数已清除') })
const setProbe = (enabled: boolean, clear = false) => linkCall(async () => { probe.value = await api.saveUnionProbe({ enabled, clear }) })

onMounted(() => { void loadLink();  void load(); void loadServers(); void loadLeaves() })
</script>

<template>
  <div class="qqrobot-page">
    <YdPageHeader title="绑定设置" description="社交账号与游戏账号的绑定方式、验证码与消息模板">
      <YdButton variant="outline" :disabled="loading || saving" @click="load(); loadServers()">重新加载</YdButton>
      <YdButton :loading="saving" :disabled="!loaded || loading" @click="save">保存设置</YdButton>
    </YdPageHeader>
    <YdAlert v-if="loadError" variant="destructive" title="设置加载失败" :description="loadError" class="qqrobot-load-error" />
    <YdLoadingOverlay :loading="loading">
      <YdSettingsLayout v-model="activeAnchor" :list="anchors" surface width-class="max-w-5xl">
<template #mode><YdSettingsSection title="绑定模式" description="决定绑定是双向验证，还是完全信任社交平台身份">
              <YdSelect v-model="draft.bindMode" :options="modeOptions" aria-label="绑定模式" />
              <p class="qqrobot-muted">
                {{ draft.bindMode === 'dual'
                  ? '玩家进服时被拦下并拿到验证码，在 QQ 群里发送这串码即完成绑定，随后可正常进服。'
                  : '以社交平台身份为准：QQ 侧通过即视为绑定成功，不再要求游戏内输入验证码。' }}
              </p>
              <div class="qqrobot-grid">
                <label class="qqrobot-field qqrobot-wide">
                  <span>强制绑定的服务器</span>
                  <YdSelect v-model="draft.forcedServers" multiple :options="forcedOptions"
                    aria-label="强制绑定的服务器" placeholder="选择服务器" />
                  <small class="qqrobot-muted">仅在列表内的服务端执行强制绑定，留空表示全部允许游客进入。</small>
                </label>
                <label class="qqrobot-field">
                  <span>通用前缀</span>
                  <YdInput v-model="draft.commonPrefix" placeholder="默认无前缀" />
                </label>
                <label class="qqrobot-field">
                  <span>每个官网账号 / QQ 的游戏 ID 数</span>
                  <YdNumberField v-model="draft.accountsPerSocial" :min="1" :max="2" />
                  <small class="qqrobot-muted">主号包含在内，最多 2 个。</small>
                </label>
              </div>
              <div class="qqrobot-switch-list">
                <label class="qqrobot-switch-row">
                  <span><strong>启用无关键词模式</strong><small>检测到有效验证码就直接响应，无需先发「绑定」</small></span>
                  <YdSwitch v-model="draft.noKeywordMode" />
                </label>
                <label class="qqrobot-switch-row">
                  <span><strong>禁止中文名</strong><small>仅信任模式生效，不允许绑定非标准用户名</small></span>
                  <YdSwitch v-model="draft.forbidChinese" />
                </label>
                <label class="qqrobot-switch-row">
                  <span><strong>允许解绑</strong><small>允许玩家在群里发送解绑关键词解除绑定</small></span>
                  <YdSwitch v-model="draft.allowUnbind" />
                </label>
              </div>
            </YdSettingsSection></template>
<template #code><YdSettingsSection title="验证码" description="玩家进服时由服务端签发并直接显示在拦截提示里，玩家把它发到 QQ 群完成绑定">
              <div class="qqrobot-grid">
                <label class="qqrobot-field">
                  <span>生成模式</span>
                  <YdSelect v-model="draft.codeCharset" :options="charsetOptions" />
                </label>
                <label class="qqrobot-field">
                  <span>验证码长度</span>
                  <YdNumberField v-model="draft.codeLength" :min="4" :max="12" />
                </label>
                <label class="qqrobot-field">
                  <span>有效时间（分钟）</span>
                  <YdNumberField v-model="draft.codeTtlMinutes" :min="1" :max="120" />
                </label>
                <label class="qqrobot-field">
                  <span>绑定关键词</span>
                  <YdInput v-model="draft.bindKeyword" placeholder="绑定" />
                </label>
                <label class="qqrobot-field">
                  <span>解绑关键词</span>
                  <YdInput v-model="draft.unbindKeyword" placeholder="解绑" />
                </label>
              </div>
              <div class="qqrobot-sample">
                <div class="qqrobot-sample-label">示例</div>
                <div class="qqrobot-sample-body">
                  <span class="qqrobot-sample-q">玩家</span>
                  <span class="qqrobot-sample-text">发送「{{ draft.bindKeyword || '绑定' }} Steve」</span>
                  <span class="qqrobot-sample-arrow">→</span>
                  <span class="qqrobot-sample-code">{{ draft.codeCharset === 'numeric' ? '1'.repeat(draft.codeLength) : 'A'.repeat(draft.codeLength) }}</span>
                  <span class="qqrobot-sample-hint">{{ draft.codeTtlMinutes }} 分钟内有效</span>
                </div>
              </div>
            </YdSettingsSection></template>
<template #message><YdSettingsSection title="消息模板" description="支持 &amp; 颜色代码；可用占位符 #account（社交账号）、#name（昵称）、#why（失败原因）">
              <div class="qqrobot-message-list">
                <label v-for="field in messageFields" :key="field.key" class="qqrobot-message-item">
                  <span class="qqrobot-message-label">
                    <strong>{{ field.label }}</strong>
                    <small>{{ field.hint }}</small>
                  </span>
                  <YdTextarea v-model="draft[field.key]" :rows="2" />
                </label>
              </div>
            </YdSettingsSection></template>
<template #event><YdSettingsSection title="联动事件" description="玩家绑定成功后，以控制台身份在绑定所在服务器执行命令，可对接其他插件的发放逻辑">
              <div class="qqrobot-inline">
                <YdInput v-model="commandDraft" placeholder="例如 give $player diamond 1"
                  @keyup.enter="addCommand" />
                <YdButton variant="outline" @click="addCommand">添加</YdButton>
              </div>
              <div class="qqrobot-tags">
                <span class="qqrobot-chip ghost">$player 玩家名</span>
                <span class="qqrobot-chip ghost">$account 社交账号</span>
                <span class="qqrobot-chip ghost">$name 社交昵称</span>
              </div>
              <div class="qqrobot-command-list">
                <code v-for="command in draft.bindSuccessCommands" :key="command">
                  {{ command }}
                  <YdButton size="sm" variant="ghost" :aria-label="`移除命令 ${command}`" @click="removeCommand(command)">移除</YdButton>
                </code>
                <span v-if="!draft.bindSuccessCommands.length" class="qqrobot-muted">
                  暂无联动命令，绑定成功时不做额外操作。
                </span>
              </div>
            </YdSettingsSection></template>
<template #entry><YdSettingsSection title="入群才能进服" description="开启后，主号和小号都要求官网账号审核通过、且本人 QQ 在已启用的群内；退群立即不能进服，正在服务器里的主号和小号会被踢出。所有接入进服检查的服务器都生效。">
              <div class="qqrobot-switch-list">
                <label class="qqrobot-switch-row">
                  <span><strong>在 QQ 群内才能进服</strong><small>默认关闭。开启前请先在群组管理里配置并启用 QQ 群。</small></span>
                  <YdSwitch v-model="draft.groupEntryRequired" />
                </label>
              </div>
              <div v-if="draft.groupEntryRequired" class="qqrobot-grid">
                <label class="qqrobot-field">
                  <span>从未关联过 QQ 群的老玩家</span>
                  <YdSelect v-model="draft.groupEntryUnlinked" :options="unlinkedOptions" placeholder="请选择" aria-label="从未关联过 QQ 群的老玩家" />
                  <small class="qqrobot-muted">开启之前就通过审核的玩家。开启之后的新玩家一律须先入群；关联过又退群的不算在内。</small>
                </label>
                <label v-if="draft.groupEntryUnlinked === 'until'" class="qqrobot-field">
                  <span>宽限到（当天仍可进服）</span>
                  <YdInput v-model="draft.groupEntryUnlinkedUntil" type="date" />
                </label>
              </div>
              <p v-if="draft.groupEntryRequired && Number(draft.groupEntrySince)" class="qqrobot-muted">
                开启时间：{{ new Date(Number(draft.groupEntrySince)).toLocaleString() }}
              </p>
            </YdSettingsSection></template>
<template #leave><YdSettingsSection title="退群处理" description="只处理已在群组管理中配置并启用的群。开启「入群才能进服」时，退群当场就不能进服；这里设置的停用或通知先等 10 分钟，期间重新入群或在群里发言就取消；仍在另一个已启用的群时不处理。">
              <YdSelect v-model="draft.groupLeaveMode" :options="leaveOptions" aria-label="退群处理方式" />
              <p class="qqrobot-muted">
                {{ draft.groupLeaveMode === 'lock'
                  ? '停用其官网账号下主号与全部小号的游戏登录，游戏 ID 保留；回群后在官网即可重新开通。没有关联官网账号的成员只通知。'
                  : draft.groupLeaveMode === 'notify'
                    ? '只记录和通知，不停用任何人。建议先用这个模式观察一周，再决定是否停用。'
                    : '退群后不做任何处理，也不记录。' }}
              </p>
              <div class="qqrobot-leaves">
                <div class="qqrobot-leaves-head"><strong>近 30 天退群记录</strong>
                  <YdButton variant="outline" size="sm" :loading="leavesLoading" @click="loadLeaves">刷新</YdButton></div>
                <p v-if="leavesError" class="qqrobot-muted">{{ leavesError }}</p>
                <p v-else-if="!leaves.length" class="qqrobot-muted">暂无记录</p>
                <ul v-else>
                  <li v-for="row in leaves" :key="row.id">
                    <span>{{ new Date(row.leftAt).toLocaleString() }}</span>
                    <span>{{ row.who }}</span>
                    <strong>{{ leaveState(row) }}</strong>
                    <small v-if="row.players?.length" class="qqrobot-muted">{{ row.players.join('、') }}</small>
                  </li>
                </ul>
              </div>
</YdSettingsSection></template>
<template #link><YdSettingsSection title="官网验证码" description="审核通过的玩家在官网看到 6 位验证码，填进入群申请，或在群里 @机器人 / 发「绑定 验证码」，填对即关联。24 小时内玩家可在官网解除。">
              <p v-if="guard" class="qqrobot-muted">当前有效验证码 {{ guard.activeCodes }} 个。24 小时内，同一成员填错 {{ guard.memberLimit }} 次、同一个群累计填错 {{ guard.groupLimit }} 次后停止核对；已关联的玩家不受影响。</p>
              <ul v-if="guard?.groups.length" class="qqrobot-link-list">
                <li v-for="row in guard.groups" :key="row.group"><strong>{{ row.group }}</strong> 填错 {{ row.misses }} 次{{ row.paused ? '，已停止核对' : '' }}</li>
              </ul>
              <div class="qqrobot-inline">
                <YdButton variant="outline" size="sm" :loading="linkBusy" @click="loadLink">刷新</YdButton>
                <YdButton v-if="guard?.groups.length" variant="outline" size="sm" :disabled="linkBusy" @click="resetGuard">清除错误次数</YdButton>
              </div>
              <div class="qqrobot-switch-list">
                <label class="qqrobot-switch-row">
                  <span><strong>测试：比对 unionid</strong><small>立即生效，默认关闭。只记录群事件里的 union_openid 与官网 QQ 登录是否一致，以及字段名；不保存 ID 和内容。「QQ 登录设置」里的同名开关也要打开，玩家需重新登录一次官网。</small></span>
                  <YdSwitch :model-value="probe?.enabled ?? false" :disabled="linkBusy || !probe" @update:model-value="setProbe(Boolean($event))" />
                </label>
              </div>
              <ul v-if="probe?.records.length" class="qqrobot-link-list">
                <li v-for="row in probe.records" :key="row.kind">
                  <strong>{{ row.kind }}</strong> 一致 {{ row.match ?? 0 }} · 不一致 {{ row.noMatch ?? 0 }} · 没有该字段 {{ row.absent ?? 0 }} · 未关联 {{ row.notLinked ?? 0 }} · 登录无 unionid {{ row.noLoginUnionId ?? 0 }}
                  <small class="qqrobot-muted">字段：{{ row.fields.join('、') }}</small>
                </li>
              </ul>
              <YdButton v-if="probe?.records.length" variant="ghost" size="sm" :disabled="linkBusy" @click="setProbe(probe.enabled, true)">清空比对结果</YdButton>
</YdSettingsSection></template>
<template #card><YdSettingsSection title="群名片更改" description="绑定成功后按该成员名下的全部游戏账号更新群名片；消息校正会增加一次绑定查询。">
              <div class="qqrobot-switch-list">
                <label class="qqrobot-switch-row">
                  <span><strong>绑定成功后改名</strong><small>绑定或解绑成功后将群名片改为已绑定的游戏账号，多个账号用空格分隔。</small></span>
                  <YdSwitch v-model="draft.renameOnBindSuccess" />
                </label>
                <label class="qqrobot-switch-row">
                  <span><strong>不允许用户改名</strong><small>成员发消息时检查并校正群名片，可能增加响应耗时。</small></span>
                  <YdSwitch v-model="draft.preventUserRename" />
                </label>
                <label class="qqrobot-switch-row">
                  <span><strong>忽略已包含绑定名的用户</strong><small>昵称或群名片已包含任意绑定游戏名时跳过改名。</small></span>
                  <YdSwitch v-model="draft.ignoreAlreadyBoundName" />
                </label>
                <label class="qqrobot-switch-row">
                  <span><strong>忽略群主</strong><small>不修改群主的群名片。</small></span>
                  <YdSwitch v-model="draft.ignoreGroupOwner" />
                </label>
                <label class="qqrobot-switch-row">
                  <span><strong>忽略管理员</strong><small>不修改管理员或群管的群名片。</small></span>
                  <YdSwitch v-model="draft.ignoreGroupAdmins" />
                </label>
              </div>
              <label class="qqrobot-field qqrobot-wide">
                <span>忽略改名的自定义权限组</span>
                <YdTextarea :model-value="draft.ignoredPermissionGroups.join('\n')" :rows="2"
                  placeholder="每行一个角色或权限组名称，例如 staff、vip"
                  @update:model-value="setIgnoredPermissionGroups(String($event ?? ''))" />
                <small class="qqrobot-muted">事件中的角色名命中任意一项时跳过改名。</small>
              </label>
            </YdSettingsSection></template>
      </YdSettingsLayout>
    </YdLoadingOverlay>
  </div>
</template>
