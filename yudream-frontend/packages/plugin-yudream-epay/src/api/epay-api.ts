import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Credentials, EpayOrder, Integration, Merchant, MerchantSave, Page } from '../types'

export function createEpayApi(sdk: YuDreamPluginSdk) {
  return {
    merchants: (page = 1, size = 10, keyword = '') => sdk.http.get<Page<Merchant>>(`/admin/merchants?page=${page}&size=${size}&keyword=${encodeURIComponent(keyword)}`),
    createMerchant: (data: MerchantSave) => sdk.http.request<Credentials>('/admin/merchants', { method: 'POST', data }),
    updateMerchant: (pid: string, data: MerchantSave) => sdk.http.request<Merchant>(`/admin/merchants/${encodeURIComponent(pid)}`, { method: 'PUT', data }),
    rotateKey: (pid: string) => sdk.http.request<Credentials>(`/admin/merchants/${encodeURIComponent(pid)}/key`, { method: 'POST' }),
    orders: (page = 1, size = 10, pid = '') => sdk.http.get<Page<EpayOrder>>(`/admin/orders?page=${page}&size=${size}&pid=${encodeURIComponent(pid)}`),
    retry: (tradeNo: string) => sdk.http.request<{ queued: boolean }>(`/admin/orders/${encodeURIComponent(tradeNo)}/notify`, { method: 'POST' }),
    integration: () => sdk.http.get<Integration>('/admin/integration'),
  }
}

export function can(sdk: YuDreamPluginSdk, action: string) {
  return sdk.account?.permissions.includes('*') || sdk.account?.permissions.includes(`plugin:yudream-epay:${action}`)
}
export function errorMessage(error: unknown) { return error instanceof Error ? error.message : '操作失败，请重试' }
