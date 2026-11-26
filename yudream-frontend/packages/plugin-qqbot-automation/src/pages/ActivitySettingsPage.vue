<script setup lang="ts">
import {
  YdAlert, YdButton, YdForm, YdFormItem, YdLoadingOverlay, YdNumberField, YdPageHeader,
  YdSelect, YdSettingsLayout, YdSettingsSection, YdSwitch, YdTablePicker, YdTag, YdTextarea,
  YdTimePicker, useYdModal, useYdToast, type TableColumn, type YdTablePickerQuery,
} from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { activityPermission } from '../api/activity-api'
import { activityError, emptyActivityPolicy, type ActivityMemberOption, type ActivityPolicy } from '../activity-types'
import { useActivityScope } from '../composables/useActivityScope'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const { api, connectionId, channelId, selection, officialNotice, connectionOptions, groupOptions, ready, loadingScope, scopeError, initialize } = useActivityScope(props.sdk, true)
const toast = useYdToast()
const modal = useYdModal()
const form = ref<ActivityPolicy>(emptyActivityPolicy())
const inherited = ref(false)
const memberLabels = ref<Record<string, string>>({})
const loading = ref(false)
const loaded = ref(false)
const saving = ref(false)
const error = ref('')
const section = ref('scope')
let generation = 0
let disposed = false
const canEdit = computed(() => activityPermission(props.sdk, 'edit'))
const disabled = computed(() => !ready.value || !loaded.value || loading.value || saving.value || !canEdit.value)
const sections = [
  { label: '监测范围', value: 'scope', icon: 'i-ri:team-line' },
  { label: '定时播报', value: 'schedule', icon: 'i-ri:timer-line' },
  { label: '数据保留', value: 'retention', icon: 'i-ri:database-2-line' },
]
const timeZones = computed(() => [...new Set([
  Intl.DateTimeFormat().resolvedOptions().timeZone, form.value.timeZone, 'Asia/Shanghai', 'UTC',
  'America/New_York', 'America/Los_Angeles', 'Europe/London', 'Asia/Tokyo',
])].filter(Boolean).map(value => ({ label: value, value })))
const pickerColumns: TableColumn<ActivityMemberOption>[] = [
  { accessorKey: 'name', header: '成员', minWidth: 160 },
  { accessorKey: 'id', header: 'QQ 号', minWidth: 140 },
]

async function load() {
  const current = ++generation
  loaded.value = false
  error.value = ''
  inherited.value = false
  form.value = emptyActivityPolicy()
  memberLabels.value = {}
  if (!ready.value) { loading.value = false; return }
  loading.value = true
  try {
    const result = await api.policy(connectionId.value, channelId.value)
    if (disposed || current !== generation) return
    form.value = result.policy
    inherited.value = result.inherited
    memberLabels.value = result.memberLabels
    loaded.value = true
  }
  catch (cause) { if (!disposed && current === generation) error.value = activityError(cause, '加载活跃度设置失败') }
  finally { if (!disposed && current === generation) loading.value = false }
}

async function fetchMembers(query: YdTablePickerQuery) {
  const current = generation
  const result = await api.memberOptions(connectionId.value, channelId.value, query.page, query.size, query.keyword)
  if (disposed || current !== generation) return { list: [], total: 0 }
  for (const member of result.records) memberLabels.value[member.id] = `${member.name}（${member.id}）`
  return { list: result.records, total: result.total }
}

function setPushTime(value: string | (string | undefined)[] | undefined) {
  form.value.pushTime = typeof value === 'string' ? value : ''
}

async function save() {
  if (disabled.value) return
  if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(form.value.pushTime)) { error.value = '请选择有效的播报时间'; return }
  if (!Number.isFinite(form.value.timeoutDays) || form.value.timeoutDays < 0.01 || form.value.timeoutDays > 365) { error.value = '潜水阈值须为 0.01～365 天'; return }
  if (form.value.retentionDays < Math.max(7, form.value.timeoutDays) || form.value.retentionDays > 365) { error.value = '保留天数须为 7～365，且不小于潜水阈值'; return }
  if (!form.value.alertTemplate.trim() || form.value.alertTemplate.length > 500) { error.value = '播报模板须为 1～500 个字符'; return }
  saving.value = true
  error.value = ''
  try {
    await api.savePolicy({ ...form.value, connectionId: connectionId.value, channelId: channelId.value })
    inherited.value = false
    toast.success(channelId.value ? '已保存该群的活跃度设置' : '已保存连接默认设置')
  }
  catch (cause) { error.value = activityError(cause, '保存活跃度设置失败'); toast.error(error.value) }
  finally { saving.value = false }
}

function confirmInherit() {
  const connection = connectionId.value
  const group = channelId.value
  modal.confirm({
    title: '恢复连接默认设置', content: '该群现有的活跃度设置将被移除，并立即继承连接默认配置。成员记录会保留。',
    onConfirm: async () => {
      saving.value = true
      try { await api.inherit(connection, group); toast.success('已恢复继承'); await load() }
      catch (cause) { error.value = activityError(cause); toast.error(error.value) }
      finally { saving.value = false }
    },
  })
}

watch([connectionId, channelId, ready], () => void load())
onBeforeUnmount(() => { disposed = true; generation++ })
</script>

<template>
  <div class="min-h-full bg-card">
    <YdPageHeader title="活跃度设置" description="按连接设置默认规则，也可为单个群完整覆盖。">
      <div class="flex flex-wrap gap-2">
        <YdButton v-if="channelId && !inherited" variant="outline" :disabled="disabled" @click="confirmInherit">恢复连接默认</YdButton>
        <YdButton :disabled="disabled" :loading="saving" @click="save">{{ channelId ? '保存该群设置' : '保存连接默认' }}</YdButton>
      </div>
    </YdPageHeader>
    <div class="mx-5 mt-4 grid gap-3">
      <YdAlert v-if="scopeError" variant="destructive" title="连接加载未完成">
        <p>{{ scopeError }}</p>
        <YdButton variant="outline" size="sm" :disabled="loadingScope" @click="initialize">重试连接</YdButton>
      </YdAlert>
      <YdAlert v-if="error" variant="destructive" title="操作未完成" :description="error" />
      <YdAlert v-if="officialNotice" title="官方 QQ 统计范围" :description="officialNotice" />
      <YdAlert v-if="!canEdit" title="只读访问" description="保存和恢复设置需要「配置群活跃度」权限。" />
      <div class="grid grid-cols-1 gap-3 md:grid-cols-2">
        <YdSelect v-model="connectionId" :options="connectionOptions" placeholder="选择 QQ 连接" :disabled="saving || loadingScope" aria-label="QQ 连接" />
        <YdSelect v-model="selection" :options="groupOptions" placeholder="选择配置范围" :disabled="saving || loadingScope || !connectionId" aria-label="配置范围" allow-search />
      </div>
      <p v-if="ready" class="text-sm text-muted-foreground">
        <YdTag v-if="inherited" variant="secondary">继承连接默认</YdTag>
        {{ channelId ? '保存后，该群的全部活跃度规则将独立于连接默认配置。' : '启用连接默认监测会覆盖此连接下全部群；只监测少数群时，请保持默认关闭，再为目标群单独启用。' }}
      </p>
    </div>
    <YdLoadingOverlay :loading="loading">
      <YdSettingsLayout v-model="section" :list="sections" surface scroll width-class="max-w-[880px]">
        <template #scope>
          <YdSettingsSection title="监测范围" description="支持 Milky 与官方 QQ 群消息，不保存消息正文。此处的监测开关独立于其他群自动化功能。">
            <YdForm :model="form" class="space-y-5">
              <YdFormItem label="启用活跃度监测" extra="启用后会自动同步成员，记录群内文字、图片等实际收到的发言。">
                <YdSwitch v-model="form.enabled" :disabled="disabled" aria-label="启用活跃度监测" />
              </YdFormItem>
              <YdFormItem label="仅监测白名单" extra="关闭时监测全体群成员；开启且白名单为空时不播报任何成员。">
                <YdSwitch v-model="form.whitelistMode" :disabled="disabled" aria-label="仅监测白名单" />
              </YdFormItem>
              <YdFormItem label="白名单成员" extra="候选来自已同步或已收到消息的群成员。可先到「群活跃度」同步成员，再选择；支持跨页选择。">
                <YdTablePicker :key="`${connectionId}:${channelId}`" v-model="form.whitelistUserIds" :columns="pickerColumns" :fetcher="fetchMembers" :initial-labels="memberLabels" row-key="id" label-key="name" title="选择监测成员" placeholder="选择白名单成员" :disabled="disabled" />
              </YdFormItem>
              <YdAlert v-if="form.whitelistMode && !form.whitelistUserIds.length" title="白名单为空" description="当前规则不会产生潜水提醒，请选择需要监测的成员。" />
            </YdForm>
          </YdSettingsSection>
        </template>
        <template #schedule>
          <YdSettingsSection title="定时播报" description="无潜水成员时不发消息。每日按所选时区执行；启动时会补检当天已到时间的任务。">
            <YdForm :model="form" class="space-y-5">
              <div class="grid grid-cols-1 gap-4 md:grid-cols-2">
                <YdFormItem label="每日播报时间" required><YdTimePicker :model-value="form.pushTime" format="HH:mm" :allow-clear="false" :disabled="disabled" @update:model-value="setPushTime" /></YdFormItem>
                <YdFormItem label="播报时区" required><YdSelect v-model="form.timeZone" :options="timeZones" :disabled="disabled" /></YdFormItem>
              </div>
              <YdFormItem label="潜水阈值（天）" required extra="按连续 24 小时计算，支持小数；无法取得最后发言时间时，从首次观察开始计时。">
                <YdNumberField v-model="form.timeoutDays" :min="0.01" :max="365" :step="0.25" :disabled="disabled" />
              </YdFormItem>
              <YdFormItem label="播报模板" required extra="支持 {nickname}、{days}、{last_seen}；每条消息最多展示 50 人，完整名单可在后台分页查看。">
                <YdTextarea v-model="form.alertTemplate" :maxlength="500" :rows="4" :disabled="disabled" />
              </YdFormItem>
              <YdAlert title="发送确认" description="每日执行结果持久保存。明确失败最多尝试 3 次；超时或发送中断将标为待确认，先检查群内消息，再由有发送权限的管理员重置。" />
            </YdForm>
          </YdSettingsSection>
        </template>
        <template #retention>
          <YdSettingsSection title="数据保留" description="每天清理已离群成员的过期记录和旧播报记录；仍在群的成员保留最小时间记录，避免长期潜水者被清理后漏检。">
            <YdForm :model="form">
              <YdFormItem label="保留天数" required extra="范围 7～365 天，且不小于潜水阈值。"><YdNumberField v-model="form.retentionDays" :min="7" :max="365" :step="1" :disabled="disabled" /></YdFormItem>
            </YdForm>
          </YdSettingsSection>
        </template>
      </YdSettingsLayout>
    </YdLoadingOverlay>
  </div>
</template>
