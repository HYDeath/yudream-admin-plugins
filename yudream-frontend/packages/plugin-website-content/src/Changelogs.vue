<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdInput, YdPageHeader, YdSelect, YdSettingsSection, YdSwitch } from '@yudream/components'

type Changelog = {
  id: string
  version?: string
  title: string
  summary?: string
  items_json?: string
  log_date?: string
  tag_color?: string
  is_pinned?: string | number
  status: 'draft' | 'published'
}
type Item = { key: number, type: string, text: string }

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const records = ref<Changelog[]>([])
const editing = ref<string | null>(null)
const error = ref(''), notice = ref(''), busy = ref(false)
const today = () => new Date().toISOString().slice(0, 10)
let serial = 0
const item = (type = '调整', text = ''): Item => ({ key: ++serial, type, text })
const draft = reactive({ version: '', title: '', summary: '', date: today(), color: '', pinned: false, items: [item()] as Item[] })
const types = ['调整', '新增', '修复', '优化', '移除'].map(value => ({ value, label: value }))
const canSave = computed(() => draft.title.trim() && /^\d{4}-\d{2}-\d{2}$/.test(draft.date)
  && draft.items.every(i => i.text.trim()) && (!draft.color || /^#[0-9a-fA-F]{6}$/.test(draft.color)))

function message(e: unknown, fallback: string) {
  const response = (e as { response?: { data?: { message?: string } } })?.response
  return response?.data?.message || (e instanceof Error ? e.message : fallback)
}
function parseItems(json?: string): Item[] {
  try {
    const list = JSON.parse(json || '[]') as { type?: string, text?: string }[]
    return Array.isArray(list) && list.length ? list.map(i => item(i.type || '调整', i.text || '')) : [item()]
  } catch { return [item()] }
}
function reset() {
  editing.value = null
  Object.assign(draft, { version: '', title: '', summary: '', date: today(), color: '', pinned: false, items: [item()] })
}
function edit(record: Changelog) {
  editing.value = record.id
  Object.assign(draft, { version: record.version || '', title: record.title, summary: record.summary || '',
    date: record.log_date || today(), color: record.tag_color || '', pinned: String(record.is_pinned) === '1',
    items: parseItems(record.items_json) })
}
async function load() {
  records.value = (await props.sdk.http.get<{ records: Changelog[] }>('/admin/changelogs')).records
}
async function run(task: () => Promise<unknown>, done: string) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await task(); notice.value = done; await load() }
  catch (e) { error.value = message(e, '操作失败，请重新加载后再试') }
  finally { busy.value = false }
}
function save() {
  const body = { version: draft.version, title: draft.title, summary: draft.summary, log_date: draft.date,
    tag_color: draft.color, is_pinned: draft.pinned, items: draft.items.map(i => ({ type: i.type, text: i.text })) }
  const id = editing.value
  return run(async () => {
    if (id) await props.sdk.http.request('/admin/changelogs/' + id, { method: 'PUT', data: body })
    else await props.sdk.http.post('/admin/changelogs', body)
    reset()
  }, id ? '更新日志已保存' : '已保存为草稿，发布后玩家可见')
}
const publish = (r: Changelog, on: boolean) =>
  run(() => props.sdk.http.post('/admin/changelogs/' + r.id + (on ? '/publish' : '/unpublish'), {}), on ? '已发布，官网与启动器可见' : '已撤回为草稿')
function remove(r: Changelog) {
  if (!window.confirm('删除「' + r.title + '」后无法恢复，确定删除？')) return
  void run(() => props.sdk.http.request('/admin/changelogs/' + r.id, { method: 'DELETE' }), '已删除')
}
onMounted(() => load().catch(e => { error.value = message(e, '加载失败') }))
</script>

<template>
  <main class="changelog-admin">
    <YdPageHeader title="更新日志" />
    <YdAlert v-if="error" variant="destructive" title="操作失败" :description="error" />
    <p v-if="notice" role="status">{{ notice }}</p>
    <form @submit.prevent="save">
      <YdSettingsSection :title="editing ? '编辑更新日志' : '撰写更新日志'">
        <div class="fields">
          <label>版本号<YdInput v-model="draft.version" maxlength="32" placeholder="如 S71 或 2.1.5" /></label>
          <label>标题<YdInput v-model="draft.title" required maxlength="120" /></label>
          <label>日期<YdInput v-model="draft.date" type="date" required /></label>
          <label>标签颜色<YdInput v-model="draft.color" maxlength="7" placeholder="#1289F4" /></label>
        </div>
        <label>摘要<YdInput v-model="draft.summary" maxlength="500" /></label>
        <label class="toggle"><YdSwitch v-model="draft.pinned" aria-label="置顶" />置顶</label>
      </YdSettingsSection>
      <YdSettingsSection title="更新条目">
        <div v-for="(row, i) in draft.items" :key="row.key" class="item">
          <YdSelect v-model="row.type" :options="types" aria-label="条目类型" />
          <YdInput v-model="row.text" required maxlength="500" :aria-label="'条目 ' + (i + 1)" />
          <YdButton v-if="draft.items.length > 1" type="button" variant="outline" @click="draft.items.splice(i, 1)">移除</YdButton>
        </div>
        <YdButton type="button" variant="outline" :disabled="draft.items.length >= 100" @click="draft.items.push(item())">添加条目</YdButton>
      </YdSettingsSection>
      <div class="actions">
        <YdButton type="submit" :disabled="!canSave || busy">{{ editing ? '保存修改' : '保存为草稿' }}</YdButton>
        <YdButton v-if="editing" type="button" variant="outline" @click="reset">取消编辑</YdButton>
      </div>
    </form>
    <YdSettingsSection title="全部更新日志">
      <p v-if="!records.length">暂无更新日志</p>
      <ul class="list">
        <li v-for="r in records" :key="r.id">
          <div class="meta">
            <strong>{{ r.version ? r.version + ' · ' : '' }}{{ r.title }}</strong>
            <span>{{ r.log_date }} · {{ r.status === 'published' ? '已发布' : '草稿' }}{{ String(r.is_pinned) === '1' ? ' · 置顶' : '' }}</span>
          </div>
          <div class="row-actions">
            <YdButton variant="outline" :disabled="busy" @click="edit(r)">编辑</YdButton>
            <YdButton v-if="r.status === 'draft'" :disabled="busy" @click="publish(r, true)">发布</YdButton>
            <YdButton v-else variant="outline" :disabled="busy" @click="publish(r, false)">撤回</YdButton>
            <YdButton variant="outline" :disabled="busy" @click="remove(r)">删除</YdButton>
          </div>
        </li>
      </ul>
    </YdSettingsSection>
  </main>
</template>

<style scoped>
.changelog-admin,form{display:grid;gap:1rem}.fields{display:grid;gap:.8rem;grid-template-columns:repeat(auto-fit,minmax(12rem,1fr))}
label{display:grid;gap:.3rem}.toggle{display:flex;align-items:center;gap:.6rem;margin-top:1rem}
.item{display:grid;grid-template-columns:8rem 1fr auto;gap:.6rem;align-items:center;margin-bottom:.6rem}
.actions,.row-actions{display:flex;flex-wrap:wrap;gap:.5rem}.list{display:grid;gap:.6rem;padding:0;list-style:none}
.list li{display:flex;flex-wrap:wrap;justify-content:space-between;gap:.6rem;padding:.75rem 0;border-bottom:1px solid var(--border)}
.meta{display:grid;gap:.2rem}.meta span{font-size:.85rem;opacity:.7}
</style>
