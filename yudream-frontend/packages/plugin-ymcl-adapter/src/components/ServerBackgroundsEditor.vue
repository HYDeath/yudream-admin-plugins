<script setup lang="ts">
import { YdButton, YdFilePicker, YdIcon, useYdToast } from '@yudream/components'
import { ref } from 'vue'
import { MAX_HOME_VIDEO_MB } from '../composables/home-landing'
import type { DomainHomeServerBackground } from '../types'

/**
 * 每个大区一套独立背景：图片作为底图（也是视频封面），视频可选。
 * 启动器首页切换大区时随之切换，并在本地缓存，重复打开不再重复下载。
 */
const props = defineProps<{
	disabled: boolean
	servers: { value: string; label: string }[]
	upload: (kind: 'image' | 'video', file: File) => Promise<string>
}>()
const backgrounds = defineModel<Record<string, DomainHomeServerBackground>>({ required: true })
const toast = useYdToast()
const uploading = ref('')

function openPicker(open: () => void, reset: () => void) {
	reset()
	open()
}

function entry(serverId: string): DomainHomeServerBackground {
	return backgrounds.value[serverId] ?? { image: '', video: '' }
}

function setEntry(serverId: string, next: DomainHomeServerBackground) {
	const copy = { ...backgrounds.value }
	if (next.image || next.video) copy[serverId] = next
	else delete copy[serverId]
	backgrounds.value = copy
}

async function uploadFor(serverId: string, kind: 'image' | 'video', files: File[]) {
	const file = files[0]
	if (!file || props.disabled || uploading.value) return
	const ok = kind === 'video' ? /\.(mp4|webm)$/i.test(file.name) : /\.(png|jpe?g|gif|webp)$/i.test(file.name)
	if (!ok) {
		toast.error(kind === 'video' ? '请选择 MP4 或 WebM 视频' : '请选择 PNG、JPG、GIF 或 WebP 图片')
		return
	}
	const limit = kind === 'video' ? MAX_HOME_VIDEO_MB : 10
	if (!file.size || file.size > limit * 1024 * 1024) {
		toast.error(`${file.name} 不能为空，且不能超过 ${limit} MB`)
		return
	}
	uploading.value = `${serverId}:${kind}`
	try {
		const url = await props.upload(kind, file)
		setEntry(serverId, { ...entry(serverId), [kind]: url })
	} catch {
		// 上传失败时 uploadHomeMedia 已提示错误。
	} finally {
		uploading.value = ''
	}
}
</script>

<template>
	<p v-if="!servers.length" class="m-0 text-muted-foreground">暂无可配置的大区，请先在「服务器」中添加并绑定。</p>
	<ul v-else class="m-0 grid list-none gap-4 p-0">
		<li
			v-for="server in servers"
			:key="server.value"
			class="grid min-w-0 gap-3 rounded-lg border border-border p-3 sm:grid-cols-[10rem_1fr]"
		>
			<div class="min-w-0">
				<p class="m-0 truncate font-medium">{{ server.label }}</p>
				<p class="m-0 text-xs text-muted-foreground">
					{{ entry(server.value).image || entry(server.value).video ? '已设置独立背景' : '使用域背景' }}
				</p>
			</div>
			<div class="grid min-w-0 gap-3 sm:grid-cols-2">
				<div v-for="kind in (['image', 'video'] as const)" :key="kind" class="grid min-w-0 content-start gap-2">
					<video
						v-if="kind === 'video' && entry(server.value).video"
						:src="entry(server.value).video"
						controls
						muted
						playsinline
						preload="none"
						class="aspect-video w-full rounded-lg object-cover"
					/>
					<img
						v-else-if="kind === 'image' && entry(server.value).image"
						:src="entry(server.value).image"
						:alt="`${server.label} 背景图`"
						class="aspect-video w-full rounded-lg object-cover"
					/>
					<div
						v-else
						class="grid aspect-video w-full place-items-center rounded-lg border border-dashed border-border text-xs text-muted-foreground"
					>
						{{ kind === 'video' ? '未设置视频（可选）' : '未设置背景图' }}
					</div>
					<div class="flex items-center gap-1">
						<YdFilePicker
							:accept="kind === 'video' ? '.mp4,.webm' : '.png,.jpg,.jpeg,.gif,.webp'"
							:disabled="disabled || Boolean(uploading)"
							@select="uploadFor(server.value, kind, $event)"
						>
							<template #default="{ open, reset, disabled: pickerDisabled, triggerAttrs }">
								<YdButton
									v-bind="triggerAttrs"
									variant="outline"
									size="sm"
									:disabled="pickerDisabled"
									:loading="uploading === `${server.value}:${kind}`"
									@click="openPicker(open, reset)"
								>
									<YdIcon name="morph:upload" />{{
										entry(server.value)[kind] ? '替换' : kind === 'video' ? '上传视频' : '上传图片'
									}}
								</YdButton>
							</template>
						</YdFilePicker>
						<YdButton
							v-if="entry(server.value)[kind]"
							variant="ghost"
							size="icon-sm"
							:disabled="disabled || Boolean(uploading)"
							:aria-label="`移除${server.label}的${kind === 'video' ? '视频' : '背景图'}`"
							@click="setEntry(server.value, { ...entry(server.value), [kind]: '' })"
							><YdIcon name="morph:trash-2"
						/></YdButton>
					</div>
				</div>
			</div>
		</li>
	</ul>
</template>
