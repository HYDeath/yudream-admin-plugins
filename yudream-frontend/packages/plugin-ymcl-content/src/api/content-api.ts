import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'

export type ContentKind = 'guides' | 'updates' | 'online'

export const CONTENT_KIND_OPTIONS = [
  { label: '更新公告（updates）', value: 'updates' },
  { label: '新手指引（guides）', value: 'guides' },
  { label: '在线内容（online）', value: 'online' },
] as const

/** 二级分类白名单，与后端 ContentCategories、启动器 YMCL_CONTENT_CATEGORIES 同序同标签。 */
export const CONTENT_CATEGORY_OPTIONS = [
  { label: '公告', value: 'notice' },
  { label: '活动', value: 'event' },
  { label: '维护', value: 'maintenance' },
  { label: '规则', value: 'rule' },
  { label: '其他', value: 'other' },
] as const

/** 未分类用空串表达，与后端一致。 */
export const CONTENT_CATEGORY_UNCATEGORIZED = ''

export function contentCategoryLabel(category?: string | null): string {
  if (!category) {
    return '未分类'
  }
  return CONTENT_CATEGORY_OPTIONS.find(item => item.value === category)?.label ?? category
}

export interface ContentRecord {
  id: string
  kind: ContentKind | string
  /** 二级分类 id，空串 = 未分类；老记录无该字段 */
  category?: string | null
  /** 后端下发的中文标签，未知分类时回退显示 id 本身 */
  categoryLabel?: string | null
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
  /** 省略 = 后端保留原分类；空串 = 显式改成未分类 */
  category?: string | null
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
