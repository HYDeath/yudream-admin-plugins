import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type {
  AuditPage,
  GeetestSettings,
  OfflineChallenge,
  PublicConfig,
  VerifyResult,
} from '../types'

export interface VerifyPayload {
  username: string
  email: string
  uuid?: string
  lot_number?: string
  captcha_output?: string
  pass_token?: string
  gen_time?: string
  challengeId?: string
  nonce?: string
}

export function createGeetestApi(sdk: YuDreamPluginSdk) {
  const { http } = sdk

  return {
    config: () => http.get<PublicConfig>('/public/config'),
    challenge: (payload: { username: string, email: string, uuid?: string }) =>
      http.post<OfflineChallenge>('/public/challenge', payload),
    verify: (payload: VerifyPayload) => http.post<VerifyResult>('/public/verify', payload),

    settings: () => http.get<GeetestSettings>('/admin/settings'),
    saveSettings: (payload: GeetestSettings & { captchaKey?: string }) =>
      http.request<GeetestSettings>('/admin/settings', { method: 'PUT', data: payload }),
    audit: (page: number, size: number) =>
      http.get<AuditPage>(`/admin/audit?page=${page}&size=${size}`),
  }
}
