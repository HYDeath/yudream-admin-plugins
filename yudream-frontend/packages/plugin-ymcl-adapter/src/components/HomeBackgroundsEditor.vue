<script setup lang="ts">
import { YdButton, YdFilePicker, YdIcon, useYdImagePreview, useYdToast } from '@yudream/components'
import { ref } from 'vue'
import { MAX_HOME_SLIDES, MAX_HOME_VIDEO_MB, moveHomeSlide } from '../composables/home-landing'
import type { DomainHomeDraft } from '../types'

const props = defineProps<{
	disabled: boolean
	upload: (kind: 'image' | 'video', file: File) => Promise<string>
}>()
const slides = defineModel<DomainHomeDraft['slides']>({ required: true })
const toast = useYdToast()
const imagePreview = useYdImagePreview()
const uploading = ref('')

function openPicker(open: () => void, reset: () => void) {
	reset()
	open()
}

async function uploadBackgrounds(files: File[]) {
	if (props.disabled || uploading.value) return
	const remaining = MAX_HOME_SLIDES - slides.value.length
	if (remaining <= 0) return
	if (files.length > remaining)
		toast.error(`背景最多 ${MAX_HOME_SLIDES} 项，本次最多添加 ${remaining} 项`)
	try {
		for (const file of files.slice(0, remaining)) {
			const video = /\.(mp4|webm)$/i.test(file.name)
			if (!video && !/\.(png|jpe?g|gif|webp)$/i.test(file.name)) {
				toast.error('请选择 PNG、JPG、GIF、WebP 图片或 MP4、WebM 视频')
				continue
			}
			const limit = video ? MAX_HOME_VIDEO_MB : 10
			if (!file.size || file.size > limit * 1024 * 1024) {
				toast.error(`${file.name} 不能为空，且不能超过 ${limit} MB`)
				continue
			}
			uploading.value = file.name
			try {
				const url = await props.upload(video ? 'video' : 'image', file)
				slides.value = [
					...slides.value,
					{
						id: crypto.randomUUID(),
						image: video ? '' : url,
						video: video ? url : '',
						title: '',
						description: '',
					},
				]
			} catch {
				continue
			}
		}
	} finally {
		uploading.value = ''
	}
}

function removeSlide(id: string) {
	slides.value = slides.value.filter((slide) => slide.id !== id)
}
</script>

<template>
	<div class="grid min-w-0 gap-3">
		<YdFilePicker
			accept=".png,.jpg,.jpeg,.gif,.webp,.mp4,.webm"
			multiple
			label="上传图片或视频"
			:disabled="disabled || Boolean(uploading) || slides.length >= MAX_HOME_SLIDES"
			@select="uploadBackgrounds"
		>
			<template #default="{ open, reset, disabled: pickerDisabled, triggerAttrs }">
				<YdButton
					v-bind="triggerAttrs"
					variant="outline"
					:disabled="pickerDisabled"
					:loading="Boolean(uploading)"
					@click="openPicker(open, reset)"
				>
					<YdIcon name="morph:upload" />{{ uploading ? '正在上传…' : '上传图片或视频' }}
				</YdButton>
			</template>
		</YdFilePicker>
		<p v-if="uploading" class="m-0 truncate" role="status">{{ uploading }}</p>
		<ol
			v-if="slides.length"
			class="m-0 grid list-none grid-cols-1 gap-3 p-0 sm:grid-cols-2 lg:grid-cols-3"
		>
			<li v-for="(slide, index) in slides" :key="slide.id" class="grid min-w-0 content-start gap-2">
				<video
					v-if="slide.video"
					:src="slide.video"
					controls
					muted
					playsinline
					preload="none"
					class="aspect-video w-full rounded-lg object-cover"
				/>
				<img
					v-else
					:src="slide.image"
					:alt="slide.title || `图片 ${index + 1}`"
					class="aspect-video w-full rounded-lg object-cover"
				/>
				<div class="flex flex-wrap items-center justify-between gap-2">
					<span class="min-w-0 truncate"
						>{{ index + 1 }} · {{ slide.video ? '视频' : '图片'
						}}{{ slide.title ? ` · ${slide.title}` : '' }}</span
					>
					<div class="flex items-center gap-1">
						<YdButton
							v-if="slide.image"
							variant="ghost"
							size="icon-sm"
							:aria-label="`预览图片 ${index + 1}`"
							@click="imagePreview.open(slide.image)"
							><YdIcon name="morph:eye"
						/></YdButton>
						<YdButton
							variant="ghost"
							size="icon-sm"
							:disabled="disabled || Boolean(uploading) || index === 0"
							:aria-label="`前移背景 ${index + 1}`"
							@click="slides = moveHomeSlide(slides, index, -1)"
							><YdIcon name="morph:arrow-left"
						/></YdButton>
						<YdButton
							variant="ghost"
							size="icon-sm"
							:disabled="disabled || Boolean(uploading) || index === slides.length - 1"
							:aria-label="`后移背景 ${index + 1}`"
							@click="slides = moveHomeSlide(slides, index, 1)"
							><YdIcon name="morph:arrow-right"
						/></YdButton>
						<YdButton
							variant="ghost"
							size="icon-sm"
							:disabled="disabled || Boolean(uploading)"
							:aria-label="`移除背景 ${index + 1}`"
							@click="removeSlide(slide.id)"
							><YdIcon name="morph:trash-2"
						/></YdButton>
					</div>
				</div>
			</li>
		</ol>
	</div>
</template>
