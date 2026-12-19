export interface TripleMeta {
  enabled: boolean
  commentEnabled: boolean
  configured: boolean
  bvids: string[]
  coinsRequired: number
  clickCooldownSeconds: number
  windowMax: number
  pollIntervalSeconds: number
  proofMinutes: number
  sessionMinutes: number
  upstreamGapMillis: number
  riskBaseSeconds: number
  riskMaxSeconds: number
}
export interface VideoInfo { bvid: string, title: string, owner: string, cover: string, shown: { title: string, owner: string, cover: string } }
export interface Account { mid: string, name: string, bound?: boolean }
export interface TripleStatus { bound: boolean, mid?: string, name?: string, boundAt?: string, candidate?: Account, verified: boolean }
export interface TripleVideo { bvid: string, liked: boolean, coins: number, favoured: boolean, completed: boolean }
export interface TripleCheck { completed: boolean, videos: TripleVideo[], message: string }
export interface Qr { ticket: string, url: string, expiresAt: string, pollIntervalSeconds: number }
export interface PollResult { status: 'waiting' | 'scanned' | 'success' | 'expired', message: string, account?: Account }
export interface UidEntry { mid: string, name: string, avatar: string, owners: string[], conflict: boolean, method: string, firstAt: string, lastAt: string }
export interface Binding { userId: string, mid: string, name: string, boundAt: string }
export interface SettingSchema { sections: { code: string, title: string, fields: { key: keyof TripleMeta, label: string, type: string, min?: number, max?: number, help?: string }[] }[] }
