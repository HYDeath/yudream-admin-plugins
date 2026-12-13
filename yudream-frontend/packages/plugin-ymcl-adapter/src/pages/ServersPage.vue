<script setup lang="ts">
import { YdLoadingOverlay, YdTablePageLayout, YdPagination } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { ServerBinding, ServerView } from '../types'
import { YdButton, YdInput, YdModal, YdSelect, YdTag, useYdToast, YdResponsiveEnhancedTable } from '@yudream/components'
import type { TableColumn, ActionMenuItem } from '@yudream/components'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useYmclAdapter } from '../composables/useYmclAdapter'
import { formatTime, shortId } from '../composables/ymcl-protocol'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const model = useYmclAdapter(props.sdk)
const toast = useYdToast()
const router = useRouter()

const editOpen = ref(false)
const editingServer = ref<ServerView | null>(null)
const bindingForm = reactive({ packId: '', mcVersion: '', channel: 'stable', pinnedVersion: '', updatePolicy: 'prompt' })

const UPDATE_POLICIES = [
  { label: '提示确认', value: 'prompt' },
  { label: '后台静默', value: 'background' },
  { label: '启动时应用', value: 'launch-only' },
]
const selectedPack = computed(() => model.packs.find(pack => pack.packId === bindingForm.packId))
const channels = computed(() => [...new Set((selectedPack.value?.versions || []).map(version => version.channel || 'stable'))])

const serverColumns: TableColumn<ServerView>[] = [
  { fixed: 'left', id: 'name', header: '服务器', minWidth: 160 },
  { id: 'mcAddress', header: '地址', minWidth: 180 },
  { id: 'status', header: '状态', width: 100 },
  { id: 'binding', header: '独立整合包', minWidth: 190 },
  { id: 'release', header: '下发版本与更新', minWidth: 180 },
  { id: 'updatedAt', header: '绑定更新时间', width: 170 },
]

function serverName(row: ServerView) {
  return row.name || row.serverId || '（未命名）'
}

function statusLabel(row: ServerView) {
  const status = row.status
  if (!status) {
    return '未知'
  }
  if (typeof status === 'string') {
    if (status === 'online') return '在线'
    if (status === 'offline') return '离线'
    return '未知'
  }
  const online = (status as { online?: unknown }).online
  return online === true ? '在线' : online === false ? '离线' : '未知'
}

function statusOnline(row: ServerView) {
  const status = row.status
  if (typeof status === 'string') {
    return status === 'online'
  }
  return (status as { online?: unknown } | undefined)?.online === true
}

function bindingSummary(row: ServerView) {
  const binding = row.binding
  if (!binding) {
    return '未绑定'
  }
  if (!binding.packId) {
    return binding.mcVersion ? `纯服版本要求 ${binding.mcVersion}` : '未绑定'
  }
  return model.packs.find(pack => pack.packId === binding.packId)?.name || binding.packId
}

function policyLabel(policy?: string) {
  return UPDATE_POLICIES.find(option => option.value === (policy || 'prompt'))?.label || policy
}

function serverId(row: ServerView) {
  return row.serverId || ''
}

const packOptions = computed(() => model.packs
  .filter(pack => !pack.testOnly || editingServer.value?.testServer)
  .filter(pack => pack.packId === editingServer.value?.binding?.packId || !model.servers.some(row => row.binding?.packId === pack.packId))
  .map(pack => ({
    label: `${pack.name || pack.packId}（${pack.versions?.length || 0} 个版本）`,
    value: pack.packId,
  })))

const pinnedVersions = computed(() => (selectedPack.value?.versions || [])
  .filter(version => (version.channel || 'stable') === bindingForm.channel)
  .sort((left, right) => Number(right.releasedAt) - Number(left.releasedAt))
  .map(version => ({ label: version.version, value: version.version })))

watch(() => bindingForm.packId, () => {
  if (!editOpen.value) return
  const preferred = selectedPack.value?.defaultChannel || 'stable'
  bindingForm.channel = channels.value.includes(preferred) ? preferred : channels.value[0] || 'stable'
  bindingForm.mcVersion = ''
  bindingForm.pinnedVersion = ''
}, { flush: 'sync' })

watch(() => bindingForm.channel, () => {
  if (editOpen.value) bindingForm.pinnedVersion = ''
}, { flush: 'sync' })

function openEdit(row: ServerView) {
  if (!serverId(row)) {
    toast.error('该服务器缺少 serverId，无法绑定')
    return
  }
  editingServer.value = row
  bindingForm.packId = row.binding?.packId || ''
  bindingForm.mcVersion = row.binding?.mcVersion || ''
  bindingForm.channel = row.binding?.channel || 'stable'
  bindingForm.pinnedVersion = row.binding?.pinnedVersion || ''
  bindingForm.updatePolicy = row.binding?.updatePolicy || 'prompt'
  editOpen.value = true
}

async function submitBinding() {
  if (!editingServer.value) {
    return
  }
  const packId = bindingForm.packId
  const mcVersion = bindingForm.mcVersion.trim()
  if (!packId && !mcVersion) {
    toast.error('请选择整合包，或填写纯服版本要求')
    return
  }
  if (packId && mcVersion) {
    toast.error('整合包与版本要求二选一：整合包服请清空版本要求')
    return
  }
  // 整包绑定走 packId；纯服仅声明 mcVersion（文档整体覆盖，缺席字段即清除）。
  if (packId && (!pinnedVersions.value.length || (bindingForm.pinnedVersion && !pinnedVersions.value.some(item => item.value === bindingForm.pinnedVersion)))) {
    toast.error('请选择有可用版本的渠道和整合包')
    return
  }
  const payload: ServerBinding = packId
    ? {
        packId,
        channel: bindingForm.channel,
        pinnedVersion: bindingForm.pinnedVersion || null,
        updatePolicy: bindingForm.updatePolicy,
      }
    : { mcVersion }
  const old = editingServer.value.binding
  if (!packId && old?.optionalPackId) {
    payload.optionalPackId = old.optionalPackId
    payload.optionalChannel = old.optionalChannel
    payload.optionalPinnedVersion = old.optionalPinnedVersion
  }
  const saved = await model.saveBinding(serverId(editingServer.value), payload)
  if (saved) {
    editOpen.value = false
  }
}

onMounted(() => {
  void model.loadServers()
  void model.loadPacks()
})

/** 行操作：维护启动器侧服务器绑定 */
const rowActions: ActionMenuItem<ServerView>[] = [
  { label: '绑定', icon: 'morph:link', onClick: row => openEdit(row) },
  { label: '编辑服务器', icon: 'morph:edit', onClick: row => { void router.push({ path: '/platform/plugins/minecraft-server/admin/editor', query: { id: row.serverId } }) } },
]

</script>

<template>
  <YdTablePageLayout title="服务器与整合包" :show-search="false">
    <template #actions>
      <YdButton variant="outline" @click="router.push('/platform/plugins/ymcl-adapter/admin/packs')">整合包分发</YdButton>
      <YdButton @click="router.push('/platform/plugins/minecraft-server/admin/editor')">新增服务器</YdButton>
    </template>
    <template #table>
      <YdLoadingOverlay :loading="model.loading">
        <YdResponsiveEnhancedTable
          :actions="rowActions"
          table-root-class="max-w-full rounded-lg" table-class="min-w-[980px]"
          :columns="serverColumns"
          :data="model.servers"
          row-key="serverId"
        >
          <template #empty>
            <span class="ymcl-muted">请先新增服务器，设置玩家使用的入口地址并启用。</span>
          </template>
          <template #cell-name="{ row }">
            <div class="flex min-w-0 flex-col">
              <strong class="truncate">{{ serverName(row.original) }}</strong>
              <YdTag v-if="row.original.testServer" variant="secondary">测试服 · 需授权</YdTag>
              <span v-if="row.original.serverId" class="ymcl-muted ymcl-truncate" :title="row.original.serverId">{{ shortId(row.original.serverId) }}</span>
            </div>
          </template>
          <template #cell-mcAddress="{ row }">
            <code v-if="row.original.mcAddress" class="ymcl-hash">{{ row.original.mcAddress }}</code>
            <span v-else>-</span>
          </template>
          <template #cell-status="{ row }">
            <YdTag :variant="statusOnline(row.original) ? 'default' : 'outline'">
              {{ statusLabel(row.original) }}
            </YdTag>
          </template>
          <template #cell-binding="{ row }">
            <span :class="row.original.binding?.packId ? '' : 'ymcl-muted'">{{ bindingSummary(row.original) }}</span>
          </template>
          <template #cell-release="{ row }">
            <div v-if="row.original.binding?.packId" class="flex flex-col gap-1">
              <strong>{{ row.original.binding.targetVersion || '暂无可用版本' }}</strong>
              <span class="ymcl-muted">{{ row.original.binding.channel }} · {{ row.original.binding.pinnedVersion ? '固定版本' : '跟随最新' }} · {{ policyLabel(row.original.binding.updatePolicy) }}</span>
            </div>
            <span v-else class="ymcl-muted">{{ row.original.binding?.mcVersion ? '原版' : '待配置' }}</span>
          </template>
          <template #cell-updatedAt="{ row }">
            {{ formatTime(row.original.binding?.updatedAt) }}
          </template>
        </YdResponsiveEnhancedTable>
      </YdLoadingOverlay>
    </template>
    <template #footer>
      <YdPagination v-model:page="model.serverPager.page" v-model:size="model.serverPager.size"
        :total="model.serverPager.total" @page-change="model.loadServers" @size-change="model.loadServers" />
    </template>
  </YdTablePageLayout>

  <YdModal v-model="editOpen" :title="`绑定整合包 · ${serverName(editingServer || {})}`">
      <div class="ymcl-binding-form">
        <p v-if="editingServer?.testServer" class="ymcl-muted">这是测试服。绑定的客户端仅对有测试服权限的用户可见、可下载；请使用独立整合包，避免与公开服共用。</p>
        <p v-else class="ymcl-muted">每个服使用独立整合包。玩家登录后可切换服务器，安装或更新对应的客户端。</p>
        <div class="ymcl-form-row">
          <label class="ymcl-label">整合包</label>
          <YdSelect v-model="bindingForm.packId" :options="[{ label: '不绑定（纯服）', value: '' }, ...packOptions]" />
        </div>
        <div v-if="bindingForm.packId" class="ymcl-form-row">
          <label class="ymcl-label">渠道</label>
          <YdSelect v-model="bindingForm.channel" :options="channels.map(value => ({ label: value, value }))" />
        </div>
        <div v-if="bindingForm.packId" class="ymcl-form-row">
          <label class="ymcl-label">固定版本</label>
          <YdSelect
            v-model="bindingForm.pinnedVersion"
            :options="[{ label: '跟随渠道最新', value: '' }, ...pinnedVersions]"
          />
        </div>
        <div v-if="bindingForm.packId" class="ymcl-form-row">
          <label class="ymcl-label">更新策略</label>
          <YdSelect v-model="bindingForm.updatePolicy" :options="UPDATE_POLICIES" />
        </div>
        <div v-if="!bindingForm.packId" class="ymcl-form-row">
          <label class="ymcl-label">版本要求</label>
          <YdInput v-model="bindingForm.mcVersion" placeholder="如 1.21.1（原版/纯净服）" />
        </div>
        <p class="ymcl-muted">
          {{ bindingForm.packId ? `当前下发版本为 ${bindingForm.pinnedVersion || pinnedVersions[0]?.value || '暂无可用版本'}。跟随最新会自动使用该渠道的新版本。` : '在启动器发布控制台为每个服分别首发整合包。纯净服可直接填写游戏版本。' }}
        </p>
      </div>
      <template #footer>
        <div class="ymcl-action-row ymcl-action-row--end">
          <YdButton variant="outline" @click="editOpen = false">
            取消
          </YdButton>
          <YdButton :loading="model.saving" @click="submitBinding">
            保存绑定
          </YdButton>
        </div>
      </template>
    </YdModal>
</template>
