<script setup lang="ts">
import type { ActionMenuItem, StatusColumn, TableColumn } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { DomainAnnouncement } from '../types'
import {
	YdAlert, YdButton, YdDrawer, YdForm, YdFormItem, YdIcon, YdInput,
	YdLoadingOverlay, YdPagination, YdResponsiveEnhancedTable, YdSwitch,
	YdTablePageLayout, YdTextarea, useYdModal, useYdToast,
} from '@yudream/components'
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { createYmclApi } from '../api/ymcl-api'
import { formatTime } from '../composables/ymcl-protocol'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createYmclApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const page = ref(1)
const size = ref(20)
const keyword = ref('')
const query = ref('')
const rows = ref<DomainAnnouncement[]>([])
const total = ref(0)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const editorOpen = ref(false)
const form = reactive({ id: '', title: '', summary: '', body: '', published: false, pinned: false })
let sequence = 0
let disposed = false
const valid = computed(() => Boolean(form.title.trim() && form.body.trim()))
const columns: TableColumn<DomainAnnouncement>[] = [
	{ id: 'title', header: '公告', minWidth: 280, fixed: 'left' },
	{ id: 'pinned', header: '置顶', width: 90 },
	{ id: 'publishedAt', header: '发布时间', width: 180 },
	{ id: 'updatedAt', header: '更新时间', width: 180 },
]
const statusColumn: StatusColumn<DomainAnnouncement> = {
	statusKey: 'published', header: '发布状态', width: 100,
	statusMap: {
		true: { label: '已发布', variant: 'default', tone: 'success' },
		false: { label: '草稿', variant: 'secondary', tone: 'neutral' },
	},
}
const actions: ActionMenuItem<DomainAnnouncement>[] = [
	{ label: '编辑公告', icon: 'morph:pencil', onClick: edit },
	{ label: '删除公告', icon: 'morph:trash-2', danger: true, onClick: remove },
]

async function load() {
	const current = ++sequence
	loading.value = true
	error.value = ''
	try {
		const params = new URLSearchParams({ page: String(page.value), size: String(size.value), keyword: query.value })
		const result = await api.announcements(params.toString())
		if (disposed || current !== sequence) return
		const last = Math.max(1, Math.ceil(Number(result.total) / size.value))
		if (page.value > last) { page.value = last; return }
		rows.value = result.records
		total.value = Number(result.total)
	} catch (cause) {
		if (!disposed && current === sequence) error.value = cause instanceof Error ? cause.message : '公告列表加载失败'
	} finally {
		if (!disposed && current === sequence) loading.value = false
	}
}
function search() {
	query.value = keyword.value.trim()
	if (page.value !== 1) page.value = 1
	else void load()
}
function edit(row?: DomainAnnouncement) {
	if (saving.value) return
	Object.assign(form, { id: '', title: '', summary: '', body: '', published: false, pinned: false }, row)
	editorOpen.value = true
}
function beforeEditorClose(_action: string, done: () => void) {
	if (!saving.value) done()
}
async function save() {
	if (saving.value || !valid.value) return
	saving.value = true
	try {
		await api.saveAnnouncement({ ...form })
		if (disposed) return
		editorOpen.value = false
		toast.success(form.published ? '公告已发布，成员首页将同步更新' : '公告草稿已保存')
		await load()
	} catch (cause) {
		if (!disposed) toast.error(cause instanceof Error ? cause.message : '保存失败，当前内容已保留')
	} finally { saving.value = false }
}
function remove(row: DomainAnnouncement) {
	if (saving.value) return
	modal.confirm({
		title: '删除域公告？', content: `「${row.title}」将从成员首页移除，删除后无法恢复。`,
		beforeClose: async (action, done) => {
			if (action !== 'confirm') { done(); return }
			saving.value = true
			try {
				await api.deleteAnnouncement(row.id)
				done()
				if (!disposed) { toast.success('公告已删除'); await load() }
			} catch (cause) {
				if (!disposed) toast.error(cause instanceof Error ? cause.message : '删除失败')
			} finally { saving.value = false }
		},
	})
}
watch([page, size], () => { void load() }, { immediate: true })
onBeforeUnmount(() => { disposed = true; sequence++ })
</script>

<template>
	<YdTablePageLayout title="域公告">
		<template #actions>
			<YdButton :disabled="saving" @click="edit()"><YdIcon name="morph:plus" />新增公告</YdButton>
		</template>
		<template #search>
			<YdForm :model="{ keyword }" class="flex flex-wrap items-end gap-3" @submit.prevent="search">
				<YdFormItem label="公告标题 / 摘要" class="mb-0 min-w-48 flex-1"><YdInput v-model="keyword" placeholder="搜索公告" clearable @keydown.enter.prevent="search" /></YdFormItem>
				<YdButton variant="outline" :disabled="loading" @click="search">查询</YdButton>
				<YdButton variant="outline" :disabled="loading" @click="load">刷新</YdButton>
			</YdForm>
		</template>
		<template #table>
			<div class="flex h-full min-h-0 flex-col gap-3">
				<YdAlert v-if="error" variant="destructive" title="公告列表加载失败" :description="error" />
				<YdLoadingOverlay :loading="loading || saving" class="min-h-0 flex-1">
					<YdResponsiveEnhancedTable :columns="columns" :data="rows" :actions="actions" :status-column="statusColumn" row-key="id" table-root-class="rounded-lg overflow-hidden" table-class="min-w-[800px]">
						<template #cell-title="{ row }"><p class="font-medium">{{ row.original.title }}</p><p v-if="row.original.summary" class="mt-1 line-clamp-2 text-xs text-muted-foreground">{{ row.original.summary }}</p></template>
						<template #cell-pinned="{ row }">{{ row.original.pinned ? '置顶' : '—' }}</template>
						<template #cell-publishedAt="{ row }">{{ row.original.publishedAt ? formatTime(row.original.publishedAt) : '未发布' }}</template>
						<template #cell-updatedAt="{ row }">{{ formatTime(row.original.updatedAt) }}</template>
						<template #empty>{{ query ? '没有匹配的公告，请调整搜索条件。' : '暂无公告，可点击「新增公告」开始编辑。' }}</template>
					</YdResponsiveEnhancedTable>
				</YdLoadingOverlay>
			</div>
		</template>
		<template #footer><YdPagination v-model:page="page" v-model:size="size" :total="total" @size-change="page = 1" /></template>
	</YdTablePageLayout>
	<YdDrawer v-model="editorOpen" :title="form.id ? '编辑域公告' : '新增域公告'" description="仅已发布的公告对成员可见，置顶公告优先展示。" content-class="sm:max-w-2xl" :before-close="beforeEditorClose" :closable="!saving" :close-on-click-overlay="!saving" :close-on-press-escape="!saving">
		<YdForm :model="form" :disabled="saving">
			<YdFormItem label="标题" required><YdInput v-model="form.title" :maxlength="120" :disabled="saving" /></YdFormItem>
			<YdFormItem label="摘要" extra="可选，留空时首页取正文摘要。"><YdTextarea v-model="form.summary" :maxlength="500" :rows="2" :disabled="saving" /></YdFormItem>
			<YdFormItem label="正文" required><YdTextarea v-model="form.body" :maxlength="30000" :rows="12" :disabled="saving" /></YdFormItem>
			<YdFormItem label="发布给成员" extra="关闭时保存为草稿，普通成员不可见。"><YdSwitch v-model="form.published" :disabled="saving" /></YdFormItem>
			<YdFormItem label="置顶"><YdSwitch v-model="form.pinned" :disabled="saving" /></YdFormItem>
		</YdForm>
		<template #footer><div class="flex justify-end gap-2"><YdButton variant="outline" :disabled="saving" @click="editorOpen = false">取消</YdButton><YdButton :loading="saving" :disabled="!valid" @click="save">{{ form.published ? '保存并发布' : '保存草稿' }}</YdButton></div></template>
	</YdDrawer>
</template>
