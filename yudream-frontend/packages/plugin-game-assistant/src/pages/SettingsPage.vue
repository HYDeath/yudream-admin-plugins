<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { GroupSettings, Option, Settings } from '../types'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { YdAlert, YdButton, YdForm, YdFormItem, YdLoadingOverlay, YdPageHeader, YdSelect, YdSettingsLayout, YdSettingsSection, YdSwitch, useYdToast } from '@yudream/components'
import { createGameAssistantApi } from '../api/game-assistant-api'
import { countries } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createGameAssistantApi(props.sdk), toast = useYdToast()
const form = reactive<Settings>({ steamEnabled: true, epicEnabled: true, defaultCountry: 'CN' })
const group = reactive<GroupSettings>({ connectionId: '', channelId: '', linkPreview: false, epicPush: false })
const connections = ref<Option[]>([]), groups = ref<Option[]>([])
const connectionId = ref(''), channelId = ref(''), activeSection = ref('general')
const loading = ref(true), saving = ref(false), groupLoading = ref(false), groupSaving = ref(false)
const error = ref(''), groupError = ref(''), groupReady = ref(false)
const connectionOptions = computed(() => connections.value.map(item => ({ value: item.id, label: item.name })))
const groupOptions = computed(() => groups.value.map(item => ({ value: item.id, label: item.name })))
let active = true, groupVersion = 0
async function load() {
  loading.value = true; error.value = ''
  try {
    const [settings, available] = await Promise.all([api.settings(), api.connections()])
    if (active) { Object.assign(form, settings); connections.value = available }
  }
  catch (cause) { if (active) error.value = cause instanceof Error ? cause.message : '设置加载失败' }
  finally { if (active) loading.value = false }
}
async function save() {
  if (saving.value || loading.value || error.value) return
  saving.value = true
  try { const saved = await api.saveSettings({ ...form }); if (active) { Object.assign(form, saved); toast.success('游戏助手设置已保存') } }
  catch (cause) { if (active) toast.error(cause instanceof Error ? cause.message : '保存失败') }
  finally { if (active) saving.value = false }
}
watch(connectionId, async (connection) => {
  channelId.value = ''; groups.value = []; groupReady.value = false; groupError.value = ''
  if (!connection) return
  try { const rows = await api.groups(connection); if (active && connectionId.value === connection) groups.value = rows }
  catch (cause) { if (active && connectionId.value === connection) groupError.value = cause instanceof Error ? cause.message : '群聊选项加载失败' }
})
watch([connectionId, channelId], async ([connection, channel]) => {
  const version = ++groupVersion
  groupReady.value = false; groupError.value = ''; groupLoading.value = false
  if (!connection || !channel) return
  groupLoading.value = true
  try { const saved = await api.group(connection, channel); if (active && version === groupVersion) { Object.assign(group, saved); groupReady.value = true } }
  catch (cause) { if (active && version === groupVersion) groupError.value = cause instanceof Error ? cause.message : '群设置加载失败' }
  finally { if (active && version === groupVersion) groupLoading.value = false }
})
async function saveGroup() {
  if (!groupReady.value || groupSaving.value || groupLoading.value) return
  groupSaving.value = true
  try { await api.saveGroup({ ...group }); if (active) toast.success('群设置已保存') }
  catch (cause) { if (active) toast.error(cause instanceof Error ? cause.message : '群设置保存失败') }
  finally { if (active) groupSaving.value = false }
}
onMounted(load)
onBeforeUnmount(() => { active = false; groupVersion++ })
</script>

<template>
  <div class="min-h-full bg-card">
    <YdPageHeader title="游戏助手设置" description="控制查询能力，并为选定群聊开启链接预览或免费游戏更新推送。">
      <YdButton v-if="activeSection === 'general'" :loading="saving" :disabled="loading || !!error" @click="save">保存基础设置</YdButton>
      <YdButton v-else :disabled="!groupReady || groupLoading || loading || !!error" :loading="groupSaving" @click="saveGroup">保存当前群设置</YdButton>
    </YdPageHeader>
    <YdAlert v-if="error" variant="destructive" title="加载失败" :description="error"><YdButton variant="outline" @click="load">重试</YdButton></YdAlert>
    <YdLoadingOverlay :loading="loading">
      <YdSettingsLayout v-model="activeSection" :list="[{ label: '基础设置', value: 'general' }, { label: '群聊预览与推送', value: 'groups' }]" surface scroll width-class="max-w-[880px]">
        <template #general>
          <YdSettingsSection title="游戏查询" description="所有入口共用这些设置，包括后台、聊天命令和 AI 工具。">
            <YdForm :model="form" layout="vertical">
              <YdFormItem label="Steam 与小黑盒查询"><YdSwitch v-model="form.steamEnabled" :disabled="saving || !!error" aria-label="Steam 与小黑盒查询" /></YdFormItem>
              <YdFormItem label="Epic 免费游戏查询"><YdSwitch v-model="form.epicEnabled" :disabled="saving || !!error" aria-label="Epic 免费游戏查询" /></YdFormItem>
              <YdFormItem label="默认地区"><YdSelect v-model="form.defaultCountry" :options="countries" :disabled="saving || !!error" /></YdFormItem>
              <YdAlert title="数据来源" description="当前价格和资料来自 Steam，历史与区价来自小黑盒，免费游戏来自 Epic Games Store。无需 API Key；外部服务不可用时会说明缺失数据。结果最多缓存 2 分钟。" />
            </YdForm>
          </YdSettingsSection>
        </template>
        <template #groups>
          <YdSettingsSection title="按群启用" description="默认关闭。先选择机器人连接与群聊，再保存该群的独立配置。">
            <YdForm :model="group" layout="vertical">
              <YdFormItem label="机器人连接"><YdSelect v-model="connectionId" :options="connectionOptions" :disabled="groupSaving || !!error" placeholder="选择机器人连接" /></YdFormItem>
              <YdFormItem label="群聊"><YdSelect v-model="channelId" :options="groupOptions" :disabled="!connectionId || groupSaving || !!error" placeholder="选择群聊" /></YdFormItem>
              <YdAlert v-if="groupError" variant="destructive" title="群配置不可用" :description="groupError" />
              <YdLoadingOverlay :loading="groupLoading">
                <YdFormItem label="自动预览游戏链接" extra="识别 Steam 与小黑盒 PC 游戏详情链接及 QQ 分享卡片；同群预览间隔至少 15 秒。"><YdSwitch v-model="group.linkPreview" :disabled="!groupReady || groupSaving" aria-label="自动预览游戏链接" /></YdFormItem>
                <YdFormItem label="Epic 免费游戏更新推送" extra="约每 5 分钟检查一次；仅当前免费游戏变化时投递，成功后记录，发送失败下次重试。"><YdSwitch v-model="group.epicPush" :disabled="!groupReady || groupSaving" aria-label="Epic 免费游戏更新推送" /></YdFormItem>
              </YdLoadingOverlay>
            </YdForm>
          </YdSettingsSection>
        </template>
      </YdSettingsLayout>
    </YdLoadingOverlay>
  </div>
</template>
