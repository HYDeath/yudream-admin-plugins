/** Host JSON serializes Java Long values as strings, including epoch milliseconds. */
export type EpochMilliseconds = string | number | null | undefined

export function timestamp(value: EpochMilliseconds): number {
  if (value == null || value === '' || (typeof value === 'string' && !/^\d+$/.test(value))) return 0
  const milliseconds = typeof value === 'number' ? value : Number(value)
  return Number.isSafeInteger(milliseconds) && milliseconds > 0 && milliseconds <= 8_640_000_000_000_000 ? milliseconds : 0
}

export function time(value: EpochMilliseconds): string {
  const milliseconds = timestamp(value)
  return milliseconds ? new Date(milliseconds).toLocaleString('zh-CN', { hour12: false }) : '—'
}

export const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone
