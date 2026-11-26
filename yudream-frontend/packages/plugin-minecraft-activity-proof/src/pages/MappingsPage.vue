<script setup lang="ts">
import { YdLoadingOverlay } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { TableColumn, ActionMenuItem } from '@yudream/components'
import type { ActivityProofMapping } from '../types'
import { YdButton, YdEmpty, YdForm, YdFormItem, YdInput, YdListToolbar, YdModal, YdTablePageLayout, YdPagination, YdFilterSelect, YdResponsiveEnhancedTable } from '@yudream/components'
import { computed, onMounted, ref } from 'vue'
import { useMappings } from '../composables/useMappings'
import { formatTime } from '../composables/utils'

const props = defineProps<{
  sdk: YuDreamPluginSdk
}>()

const model = useMappings(props.sdk)
const { loading, saving, mappings, servers, minecraftReady, pager, selectedServerId, createForm } = model

const serverOptions = computed(() => servers.value.map(server => ({ label: server.name, value: server.id })))
const createOpen = ref(false)
async function beforeClose(action: 'confirm' | 'cancel' | 'close', done: () => void) {
  if (saving.value) return
  if (action !== 'confirm' || await model.create()) done()
}
function clearForm() { Object.assign(createForm, { playerId: '', playerName: '', studentNo: '' }) }

const mappingColumns: TableColumn<ActivityProofMapping>[] = [
  { id: 'player', header: '玩家', width: 220, fixed: 'left' },
  { accessorKey: 'studentNo', header: '学号', width: 160 },
  { id: 'createdAt', header: '创建时间', width: 180 },
]

onMounted(model.load)

/** 行操作：删除学号映射 */
const rowActions: ActionMenuItem<unknown>[] = [
  { label: '删除', icon: 'morph:trash-2', danger: true, disabled: () => saving.value, onClick: row => model.remove(row as never) },
]

</script>

<template>
  <div class="h-full min-h-0">
    <YdTablePageLayout title="玩家学号映射" :search-default-folded="false">
      <template #actions><YdButton :disabled="!minecraftReady || !selectedServerId || loading" @click="createOpen = true">新增映射</YdButton></template>
      <template #search>
        <YdListToolbar>
          <template #search><YdFilterSelect v-model="selectedServerId" width="100%" :min-width="0" :options="serverOptions" :disabled="!minecraftReady || loading" placeholder="选择服务器" aria-label="服务器" @update:model-value="model.changeServer" /></template>
        </YdListToolbar>
      </template>
      <template #table>
        <YdEmpty v-if="!loading && !minecraftReady" title="Minecraft 服务器未启用" description="启用服务器插件后，即可维护玩家与学号的映射。" />
        <YdLoadingOverlay v-else :loading="loading">
          <YdResponsiveEnhancedTable
            :actions="rowActions"
            row-key="id"
            table-root-class="proof-table-scroll"
            table-class="proof-table-w860"
            border
            stripe
            column-visibility
            :columns="mappingColumns"
            :data="mappings"
          >
            <template #cell-player="{ row }">
              <strong>{{ row.original.playerName || '-' }}</strong>
              <div>{{ row.original.playerId }}</div>
            </template>
            <template #cell-createdAt="{ row }">{{ formatTime(row.original.createdAt) }}</template>
          </YdResponsiveEnhancedTable>
        </YdLoadingOverlay>
      </template>
      <template #footer>
        <YdPagination
          v-model:page="pager.page"
          v-model:size="pager.size"
          :total="pager.total"
          @page-change="model.loadMappings"
          @size-change="pager.page = 1; model.loadMappings()"
        />
      </template>
    </YdTablePageLayout>
    <YdModal v-model="createOpen" title="新增玩家学号映射" show-cancel-button confirm-button-text="保存" :before-close="beforeClose" :confirm-button-loading="saving" :close-on-click-overlay="!saving" :close-on-press-escape="!saving" @closed="clearForm">
      <YdForm :model="createForm" layout="vertical" :disabled="saving">
        <YdFormItem label="玩家 ID" required><YdInput v-model="createForm.playerId" placeholder="玩家 UUID" /></YdFormItem>
        <YdFormItem label="玩家名称"><YdInput v-model="createForm.playerName" placeholder="游戏内昵称" /></YdFormItem>
        <YdFormItem label="学号" required><YdInput v-model="createForm.studentNo" placeholder="对应学生学号" /></YdFormItem>
      </YdForm>
    </YdModal>
  </div>
</template>
