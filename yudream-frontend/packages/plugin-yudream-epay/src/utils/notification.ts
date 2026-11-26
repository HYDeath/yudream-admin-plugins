import type { EpayOrder } from '../types'
import { time, timestamp } from './time'

export function notificationSummary(order: EpayOrder): string {
  if (order.status !== 'PAID') return '等待支付'
  if (timestamp(order.notifiedAt) > 0) return `已送达 · ${time(order.notifiedAt)}`
  if (order.notifyAttempts >= 12) return `重试已用尽 · ${order.notifyError ?? '可手动重试'}`
  const next = timestamp(order.nextNotifyAt) > 0 ? ` · 下次 ${time(order.nextNotifyAt)}` : ''
  return `${order.notifyError ?? '等待发送'} · 已尝试 ${order.notifyAttempts} 次${next}`
}
