<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { TableColumn } from '@yudream/components'
import { YdAlert, YdButton, YdInput, YdPageHeader, YdPageMain, YdPagination, YdResponsiveTable, YdTag } from '@yudream/components'
import { onMounted, ref, watch } from 'vue'
import { createAdminApi } from '../api/admin-api'
import { errorMessage } from '../api/bili-api'
import type { UidEntry } from '../types'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createAdminApi(props.sdk)
const records = ref<UidEntry[]>([]), total = ref(0), conflicts = ref(0), page = ref(1), size = ref(20), keyword = ref(''), onlyConflicts = ref(false)
const target = ref<{ mid: string, name: string, userId: string } | null>(null), reason = ref(''), busy = ref(false), error = ref('')
const columns: TableColumn<UidEntry>[] = [{ id: 'account', header: 'B站账号' }, { id: 'owners', header: '官网账号' }, { id: 'method', header: '核验方式' }, { id: 'last', header: '最近核验' }]
const methods: Record<string, string> = { scan: '扫码', bind: '正式绑定', comment: '评论口令', review: '历史审核' }
async function load() {
  try {
    const result = await api.uids(page.value, size.value, keyword.value, onlyConflicts.value)
    records.value = result.records; total.value = Number(result.total); conflicts.value = Number(result.conflicts); error.value = ''
  } catch (e) { error.value = errorMessage(e) }
}
function search() { if (page.value === 1) void load(); else page.value = 1 }
async function release() {
  if (!target.value || !reason.value.trim() || busy.value) return
  busy.value = true
  try { await api.release(target.value.mid, target.value.userId, reason.value.trim()); target.value = null; reason.value = ''; await load() }
  catch (e) { error.value = errorMessage(e) }
  finally { busy.value = false }
}
const time = (value: string) => Number(value) ? new Date(Number(value)).toLocaleString() : '时间未知'
watch([page, size], load)
onMounted(load)
</script>
<template>
  <div>
    <YdPageHeader title="UID 登记" description="核验过的 B站 UID 永久归属一个官网账号。解绑、凭据过期、删除官网账号都不会清除，只能在这里逐个释放。" />
    <YdPageMain>
      <YdAlert v-if="error" title="操作未完成" :description="error" />
      <YdAlert v-if="conflicts" :title="`${conflicts} 个 UID 被多个官网账号用过`" description="都是升级前的记录，系统没有替你处理。请核对后释放不该保留的账号。" />
      <form class="bili-actions" @submit.prevent="search">
        <YdInput v-model="keyword" placeholder="搜索 UID、昵称或官网账号 ID" /><YdButton type="submit" variant="outline">查询</YdButton>
        <YdButton v-if="conflicts" type="button" :variant="onlyConflicts ? 'default' : 'outline'" @click="onlyConflicts = !onlyConflicts; search()">只看冲突</YdButton>
      </form>
      <YdResponsiveTable :columns="columns" :data="records" row-key="mid" empty-text="暂无登记">
        <template #cell-account="{ row }"><div class="bili-uid"><img v-if="row.original.avatar" :src="row.original.avatar" alt=""><i v-else>bili</i><span><b>{{ row.original.name || '昵称未取到' }}</b><small>UID {{ row.original.mid }}</small></span></div></template>
        <template #cell-owners="{ row }"><div v-for="owner in row.original.owners" :key="owner" class="bili-owner"><span>{{ owner }}</span><YdButton size="sm" variant="outline" @click="target = { mid: row.original.mid, name: row.original.name, userId: owner }; reason = ''">释放</YdButton></div><YdTag v-if="row.original.conflict" variant="secondary">冲突</YdTag></template>
        <template #cell-method="{ row }">{{ methods[row.original.method] ?? row.original.method }}</template>
        <template #cell-last="{ row }">{{ time(row.original.lastAt) }}</template>
        <template #card="{ row }"><div class="bili-uid"><img v-if="row.avatar" :src="row.avatar" alt=""><i v-else>bili</i><span><b>{{ row.name || '昵称未取到' }}{{ row.conflict ? '（冲突）' : '' }}</b><small>UID {{ row.mid }} · {{ time(row.lastAt) }}</small></span></div><div v-for="owner in row.owners" :key="owner" class="bili-owner"><span>{{ owner }}</span><YdButton size="sm" variant="outline" @click="target = { mid: row.mid, name: row.name, userId: owner }; reason = ''">释放</YdButton></div></template>
      </YdResponsiveTable>
      <YdPagination v-model:page="page" v-model:size="size" :total="total" />
      <section v-if="target" class="bili-unbind" aria-label="确认释放 UID">
        <h2>释放 {{ target.name || target.mid }}</h2>
        <p>UID {{ target.mid }} 将不再属于官网账号 {{ target.userId }}，之后可被其他账号核验使用。操作会写入审计记录。</p>
        <YdInput v-model="reason" placeholder="填写释放原因" :disabled="busy" />
        <div class="bili-actions"><YdButton :loading="busy" :disabled="!reason.trim()" @click="release">确认释放</YdButton><YdButton variant="ghost" @click="target = null">取消</YdButton></div>
      </section>
    </YdPageMain>
  </div>
</template>
