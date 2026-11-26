export type EpochMilliseconds = string | number | null | undefined

/** Long timestamps arrive as decimal strings through the host JSON contract. */
export function formatTime(value: EpochMilliseconds): string {
  if (value == null || value === '' || (typeof value === 'string' && !/^\d+$/.test(value))) return '—'
  const milliseconds = typeof value === 'number' ? value : Number(value)
  if (!Number.isSafeInteger(milliseconds) || milliseconds <= 0 || milliseconds > 8_640_000_000_000_000) return '—'
  return new Date(milliseconds).toLocaleString('zh-CN', { hour12: false })
}
