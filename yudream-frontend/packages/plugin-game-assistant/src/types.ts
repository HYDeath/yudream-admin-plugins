export interface GameResult { text: string; data: Record<string, unknown> }
export interface Settings { steamEnabled: boolean; epicEnabled: boolean; defaultCountry: string }
export interface GroupSettings { connectionId: string; channelId: string; linkPreview: boolean; epicPush: boolean }
export interface Option { id: string; name: string }
export const countries = [
  { label: '中国 · CN', value: 'CN' }, { label: '美国 · US', value: 'US' },
  { label: '香港 · HK', value: 'HK' }, { label: '台湾 · TW', value: 'TW' },
  { label: '日本 · JP', value: 'JP' }, { label: '韩国 · KR', value: 'KR' },
  { label: '英国 · GB', value: 'GB' }, { label: '土耳其 · TR', value: 'TR' },
  { label: '阿根廷 · AR', value: 'AR' }, { label: '巴西 · BR', value: 'BR' },
]
