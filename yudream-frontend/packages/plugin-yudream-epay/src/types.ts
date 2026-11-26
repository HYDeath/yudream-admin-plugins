import type { EpochMilliseconds } from './utils/time'

export interface Merchant { pid: string, name: string, enabled: boolean, callbackOrigins: string[], privateCallbackAddresses?: string[], createdAt: EpochMilliseconds, updatedAt: EpochMilliseconds }
export interface MerchantSave { name: string, enabled: boolean, callbackOrigins: string[], privateCallbackAddresses?: string[] }
export interface Credentials { merchant: Merchant, key: string }
export interface EpayOrder {
  tradeNo: string, pid: string, outTradeNo: string, name: string, money: string,
  status: 'CREATED' | 'PAYING' | 'PAID', alipayTradeNo?: string, createdAt: EpochMilliseconds, paidAt: EpochMilliseconds,
  notifyAttempts: number, nextNotifyAt: EpochMilliseconds, notifiedAt: EpochMilliseconds, notifyError?: string,
}
export interface Page<T> { records: T[], total: number | string }
export interface Integration { baseUrl: string, submitUrl: string, apiPayUrl: string, queryUrl: string, type: string, signType: string, protocol: string }
