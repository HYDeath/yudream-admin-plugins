import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type {
  BallotView, EligibilityView, Page, PollDetail, PollMeta, PollPayload, PollResults, PollSummary,
  ProposalPayload, ProposalView, SettingSchema, SettingValues,
} from '../types'

function query(params: Record<string, string | number | undefined>) {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== '') {
      search.set(key, String(value))
    }
  }
  const text = search.toString()
  return text ? `?${text}` : ''
}

/** 列表端点后端统一返回 {records:[...]}，在此拆包；裸数组响应也兼容。 */
function records<T>(promise: Promise<unknown>): Promise<T[]> {
  return promise.then((body) => {
    if (Array.isArray(body)) {
      return body as T[]
    }
    const wrapped = body as { records?: T[] } | null | undefined
    return Array.isArray(wrapped?.records) ? wrapped.records : []
  })
}

const id = (value: string) => encodeURIComponent(value)

export function createPollsApi(sdk: YuDreamPluginSdk) {
  const { http } = sdk

  return {
    // === 玩家端 ===
    myPolls: () => records<PollSummary>(http.get('/me/polls')),
    meta: () => http.get<PollMeta>('/me/meta'),
    poll: (pollId: string) => http.get<PollDetail>(`/me/polls/${id(pollId)}`),
    results: (pollId: string) => http.get<PollResults>(`/me/polls/${id(pollId)}/results`),
    eligibility: (pollId: string) => http.get<EligibilityView>(`/me/polls/${id(pollId)}/eligibility`),
    vote: (pollId: string, optionIds: string[]) =>
      http.post<{ success: boolean, message: string }>(`/me/polls/${id(pollId)}/vote`, { optionIds }),
    myProposals: () => records<ProposalView>(http.get('/me/proposals')),
    submitProposal: (payload: ProposalPayload) =>
      http.post<{ success: boolean, message: string, proposal: ProposalView }>('/me/proposals', payload),
    withdrawProposal: (proposalId: string) =>
      http.post<{ success: boolean, proposal: ProposalView }>(`/me/proposals/${id(proposalId)}/withdraw`, {}),

    // === 管理端 ===
    adminPolls: (keyword: string, status: string, page: number, size: number) =>
      http.get<Page<PollSummary>>(`/admin/polls${query({ keyword, status, page, size })}`),
    adminPoll: (pollId: string) => http.get<PollDetail>(`/admin/polls/${id(pollId)}`),
    createPoll: (payload: PollPayload) => http.post<PollDetail>('/admin/polls', payload),
    updatePoll: (pollId: string, payload: PollPayload) =>
      http.request<PollDetail>(`/admin/polls/${id(pollId)}`, { method: 'PUT', data: payload }),
    deletePoll: (pollId: string) =>
      http.request<{ deleted: boolean }>(`/admin/polls/${id(pollId)}`, { method: 'DELETE' }),
    closePoll: (pollId: string) => http.post<PollDetail>(`/admin/polls/${id(pollId)}/close`, {}),
    reopenPoll: (pollId: string) => http.post<PollDetail>(`/admin/polls/${id(pollId)}/reopen`, {}),
    adminResults: (pollId: string) => http.get<PollResults>(`/admin/polls/${id(pollId)}/results`),
    ballots: (pollId: string, reveal = false) =>
      records<BallotView>(http.get(`/admin/polls/${id(pollId)}/ballots${query({ reveal: reveal ? 'true' : '' })}`)),

    adminProposals: (status: string, keyword: string, page: number, size: number) =>
      http.get<Page<ProposalView>>(`/admin/proposals${query({ status, keyword, page, size })}`),
    approveProposal: (proposalId: string, endDays: number) =>
      http.post<{ pollId: string, proposal: ProposalView }>(`/admin/proposals/${id(proposalId)}/approve`, { endDays }),
    rejectProposal: (proposalId: string, reason: string) =>
      http.post<{ success: boolean, proposal: ProposalView }>(`/admin/proposals/${id(proposalId)}/reject`, { reason }),

    // === 设置 ===
    settingSchema: () => http.get<SettingSchema>('/admin/settings/schema'),
    settings: () => http.get<{ values: SettingValues }>('/admin/settings').then(body => body.values ?? {}),
    saveSettings: (values: SettingValues) =>
      http.request<{ values: SettingValues }>('/admin/settings', { method: 'PUT', data: values })
        .then(body => body.values ?? {}),
  }
}

export type PollsApi = ReturnType<typeof createPollsApi>
