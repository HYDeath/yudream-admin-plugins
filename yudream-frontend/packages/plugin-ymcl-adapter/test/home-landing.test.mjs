import assert from 'node:assert/strict'
import test from 'node:test'
import { homeLandingDraft, moveHomeSlide } from '../src/composables/home-landing.ts'

test('轮播统一文案和独立介绍切换时保留全部内容', () => {
	const draft = homeLandingDraft({ title: '统一标题', description: '统一说明', copyMode: 'shared', slides: [{ id: 'one', image: '/one.png', title: '独立标题', description: '独立介绍' }] })
	assert.equal(draft.copyMode, 'shared')
	draft.copyMode = 'individual'
	const saved = homeLandingDraft(draft)
	assert.equal(saved.copyMode, 'individual')
	assert.equal(saved.title, '统一标题')
	assert.equal(saved.description, '统一说明')
	assert.equal(saved.slides[0].title, '独立标题')
	assert.equal(saved.slides[0].description, '独立介绍')
})

test('未发布的域不会因打开编辑器而自动启用首页', () => {
	assert.equal(homeLandingDraft().enabled, false)
})

test('补齐编辑默认值时保留扩展字段与已配置的媒体', () => {
	const draft = homeLandingDraft({
		enabled: true, future: { retained: true },
		slides: [{ id: 'one', image: '/one.png', title: '标题', future: true }],
		music: { url: '/music.ogg', volume: 0, future: true },
	})
	assert.deepEqual(draft.future, { retained: true })
	assert.equal(draft.slides[0].future, true)
	assert.equal(draft.music.future, true)
	assert.equal(draft.music.volume, 0)
	assert.equal(draft.music.url, '/music.ogg')
})

test('混合轮播重排时保留图片、视频与各自文案和扩展字段', () => {
	const previous = homeLandingDraft({ slides: [
		{ id: 'a', image: '/a.png', title: 'A' },
		{ id: 'b', video: '/b.mp4', title: '视频 B', description: '独立介绍', future: true },
		{ id: 'c', image: '/c.png', title: 'C' },
	] }).slides
	const reordered = moveHomeSlide(previous, 1, -1)
	assert.deepEqual(reordered.map(slide => [slide.id, slide.title]), [['b', '视频 B'], ['a', 'A'], ['c', 'C']])
	assert.equal(reordered[0].video, '/b.mp4')
	assert.equal(reordered[0].image, '')
	assert.equal(reordered[0].description, '独立介绍')
	assert.equal(reordered[0].future, true)
	assert.equal(previous[0].id, 'a')
	assert.deepEqual(homeLandingDraft({ slides: reordered }).slides, reordered)
})

test('重复媒体重排时保持独立背景身份', () => {
	const previous = homeLandingDraft({ slides: [
		{ id: 'a', video: '/same.mp4', title: '第一段' },
		{ id: 'b', video: '/same.mp4', title: '第二段' },
	] }).slides
	const slides = moveHomeSlide(previous, 0, 1)
	assert.deepEqual(slides.map(slide => [slide.id, slide.title]), [['b', '第二段'], ['a', '第一段']])
})
