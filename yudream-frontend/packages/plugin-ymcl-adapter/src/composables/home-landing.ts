import type { DomainHomeConfig, DomainHomeDraft } from '../types'

export const MAX_HOME_SLIDES = 12
export const MAX_HOME_VIDEO_MB = 200

/** 补齐编辑默认值，同时保留客户端与后续适配器版本声明的扩展字段。 */
export function homeLandingDraft(value?: DomainHomeConfig): DomainHomeDraft {
  const number = (value: unknown, fallback: number, min: number, max: number) =>
    typeof value === 'number' && Number.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback
  return {
    ...value,
    enabled: value?.enabled === true,
    title: value?.title || '',
    description: value?.description || '',
    copyMode: value?.copyMode === 'shared' ? 'shared' : 'individual',
    slides: (value?.slides || []).map((slide, index) => ({
      ...slide,
      id: slide.id || `background-${index}`,
      image: slide.video ? '' : slide.image || '',
      video: slide.video || '',
      title: slide.title || '',
      description: slide.description || '',
    })),
    interval: number(value?.interval, 8, 3, 60),
    overlay: number(value?.overlay, 35, 0, 85),
    focusSources: [...(value?.focusSources || [])],
    featuredServerId: value?.featuredServerId || '',
    serverBackgrounds: Object.fromEntries(
      Object.entries(value?.serverBackgrounds || {})
        .map(([id, entry]) => [id, { image: entry?.image || '', video: entry?.video || '' }] as const)
        .filter(([id, entry]) => id && (entry.image || entry.video)),
    ),
    music: {
      ...value?.music,
      url: value?.music?.url || '',
      title: value?.music?.title || '',
      autoplay: value?.music?.autoplay === true,
      volume: number(value?.music?.volume, 35, 0, 100),
    },
  }
}

/** 调整轮播顺序时整项移动，文案和扩展字段始终属于同一个背景。 */
export function moveHomeSlide(slides: DomainHomeDraft['slides'], index: number, direction: -1 | 1): DomainHomeDraft['slides'] {
	const target = index + direction
	if (index < 0 || index >= slides.length || target < 0 || target >= slides.length) return slides
	const ordered = [...slides]
	;[ordered[index], ordered[target]] = [ordered[target]!, ordered[index]!]
	return ordered
}
