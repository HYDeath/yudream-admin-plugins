import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { PollResult, Qr, TripleCheck, TripleMeta, TripleStatus } from '../types'
export function createBiliApi(sdk: YuDreamPluginSdk) {
  const { http } = sdk
  return {
    meta: () => http.get<TripleMeta>('/me/meta'),
    status: () => http.get<TripleStatus>('/me/status'),
    startQr: () => http.post<Qr>('/me/qr/start', { consent: true }),
    pollQr: (ticket: string) => http.post<PollResult>('/me/qr/poll', { ticket }),
    confirm: () => http.post<TripleStatus>('/me/binding/confirm', {}),
    reset: () => http.post('/me/session/reset', {}),
    check: () => http.post<TripleCheck>('/me/check', {}),
  }
}
export function errorMessage(error: unknown): string {
  return (error as { response?: { data?: { message?: string } } })?.response?.data?.message || (error instanceof Error ? error.message : '请求失败，请重试')
}
