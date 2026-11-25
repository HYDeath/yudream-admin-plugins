import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'

export type ContentKind = 'guides' | 'updates' | 'online'

export const CONTENT_KIND_OPTIONS = [
  { label: '更新公告（updates）', value: 'updates' },
  { label: '新手指引（guides）', value: 'guides' },
  { label: '在线内容（online）', value: 'online' },
] as const

/**
 * 二级分类（不是 kind）：后端 ContentCategories 同序同标签，两侧各一份常量。
 * 后端不校验枚举，运营可临时自定义；这里只提供常规下拉选项。
 */
export const CONTENT_CATEGORY_OPTIONS = [
  { label: '公告', value: 'notice' },
  { label: '活动', value: 'event' },
  { label: '维护', value: 'maintenance' },
  { label: '规则', value: 'rule' },
  { label: '其他', value: 'other' },
] as const

export const CONTENT_CATEGORY_LABELS: Record<string, string> = Object.fromEntries(
  CONTENT_CATEGORY_OPTIONS.map(item => [item.value, item.label]),
)

/** 后端保留值：「只看未分类」。空串已被「不按分类过滤」占用。 */
export const CONTENT_UNCATEGORIZED_FILTER = '__none__'

/** 空串 = 未分类（编辑表单里把它当作「不分类」提交）。 */
export const CONTENT_UNCATEGORIZED_VALUE = ''

export function contentCategoryLabel(category?: string | null): string {
  if (!category) return '未分类'
  return CONTENT_CATEGORY_LABELS[category] || category
}

export interface ContentRecord {
  id: string
  kind: ContentKind | string
  category?: string
  categoryLabel?: string
  title: string
  summary?: string
  body?: string
  coverUrl?: string
  url?: string
  meta?: string
  sort?: number
  enabled?: boolean
  updatedAt?: string
}

export interface ContentRecordPayload {
  id?: string
  kind: ContentKind | string
  category?: string
  title: string
  summary?: string
  body?: string
  coverUrl?: string
  url?: string
  meta?: string
  sort?: number
  enabled?: boolean
}

export interface ContentRecordPage {
  records: ContentRecord[]
  total: number
  page: number
  size: number
}

export function createContentApi(sdk: YuDreamPluginSdk) {
  return {
    list: async (params: { kind?: string; category?: string; page?: number; size?: number }) => {
      const query = new URLSearchParams()
      if (params.kind) query.set('kind', params.kind)
      if (params.category) query.set('category', params.category)
      query.set('page', String(params.page ?? 1))
      query.set('size', String(params.size ?? 10))
      return await sdk.http.get<ContentRecordPage>(
        `/admin/content/records?${query.toString()}`,
      )
    },
    save: async (payload: ContentRecordPayload) => {
      return await sdk.http.request<ContentRecord>('/admin/content/records', {
        method: 'POST',
        data: payload,
      })
    },
    remove: async (id: string) => {
      return await sdk.http.request<{ deleted: boolean; id: string }>(
        `/admin/content/records/${encodeURIComponent(id)}`,
        { method: 'DELETE' },
      )
    },
  }
}
