<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { TableColumn } from '@yudream/components'
import { YdAlert, YdButton, YdInput, YdPageHeader, YdPageMain, YdPagination, YdResponsiveTable } from '@yudream/components'
import { onMounted, ref, watch } from 'vue'
import { createAdminApi } from '../api/admin-api'
import { errorMessage } from '../api/bili-api'
import type { Binding } from '../types'
import UidRegistry from './UidRegistry.vue'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAdminApi(props.sdk)
const records = ref<Binding[]>([]), total = ref(0), page = ref(1), size = ref(20), keyword = ref(''), reason = ref(''), selected = ref<Binding | null>(null), busy = ref(false), error = ref('')
const columns: TableColumn<Binding>[] = [{ accessorKey: 'userId', header: '后台用户' }, { accessorKey: 'mid', header: 'B站 UID' }, { accessorKey: 'name', header: '昵称' }, { id: 'actions', header: '管理' }]
async function load() { try { const result = await api.bindings(page.value, size.value, keyword.value); records.value = result.records; total.value = Number(result.total); error.value = '' } catch (e) { error.value = errorMessage(e) } }
async function unbind() { if (!selected.value || !reason.value.trim() || busy.value) return; busy.value = true; try { await api.unbind(selected.value.userId, reason.value.trim()); selected.value = null; reason.value = ''; await load() } catch (e) { error.value = errorMessage(e) } finally { busy.value = false } }
watch([page, size], load)
onMounted(load)
</script>
<template>
  <div>
    <YdPageHeader title="B站绑定管理" description="正式绑定与扫码临时会话分开保存。解绑会撤销当前核验凭据，并记录操作人与原因。" />
    <YdPageMain>
      <YdAlert v-if="error" title="操作未完成" :description="error" />
      <div class="bili-actions"><YdInput v-model="keyword" placeholder="搜索用户、UID 或昵称" /><YdButton variant="outline" @click="page = 1; load()">查询</YdButton></div>
      <YdResponsiveTable :columns="columns" :data="records" row-key="userId" empty-text="暂无正式绑定">
        <template #cell-actions="{ row }"><YdButton size="sm" variant="outline" @click="selected = row.original; reason = ''">解绑</YdButton></template>
        <template #card="{ row }"><div><p>{{ row.name }} · {{ row.mid }}</p><p>用户 {{ row.userId }}</p><YdButton size="sm" variant="outline" @click="selected = row; reason = ''">解绑</YdButton></div></template>
      </YdResponsiveTable>
      <YdPagination v-model:page="page" v-model:size="size" :total="total" />
      <section v-if="selected" class="bili-unbind" aria-label="确认解绑">
        <h2>确认解绑 {{ selected.name || selected.mid }}</h2>
        <p>该用户需要重新扫码和核验后才能建立绑定。解绑不会释放 UID，其他账号仍不能使用它；要释放请到「UID 登记」。</p>
        <YdInput v-model="reason" placeholder="填写解绑原因" :disabled="busy" />
        <div class="bili-actions"><YdButton :loading="busy" :disabled="!reason.trim()" @click="unbind">确认解绑</YdButton><YdButton variant="ghost" @click="selected = null">取消</YdButton></div>
      </section>
    </YdPageMain>
    <UidRegistry :sdk="sdk" />
  </div>
</template>
