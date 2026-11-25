export interface PollSummary {
  id: string
  title: string
  description: string
  type: 'single' | 'multiple'
  status: 'draft' | 'active' | 'closed'
  startAt: number | string
  endAt: number | string
  allowRevote: boolean
  showResultsBeforeEnd: boolean
  showVoterNames: boolean
  minServerDays: number
  maxInactiveDays: number
  source: 'official' | 'player'
  sourceLabel: string
  tagColor: string
  proposalId: string
  optionCount: number
  totalVotes: number | string
  participantCount: number | string
  accepting: boolean
  createdAt: number | string
  updatedAt: number | string
}

export interface PollOptionView {
  id: string
  text: string
  order: number
  /** -1 表示投票未结束且不允许提前公开结果 */
  voteCount: number | string
}

export interface PollDetail extends PollSummary {
  options: PollOptionView[]
  myOptionIds: string[]
}

export interface PollResultItem {
  id: string
  optionId: string
  optionText: string
  voteCount: number | string
  percentage: string
}

export interface PollResults {
  results: PollResultItem[]
  totalVotes: number | string
  participantCount: number | string
}

export interface EligibilityView {
  eligible: boolean
  reason: string
  hasVoted: boolean
  activitySource?: string
}

export interface BallotView {
  voterKey: string
  voterLabel?: string
  optionIds: string[]
  ipFingerprint: string
  createdAt: number | string
  updatedAt: number | string
}

export interface ProposalView {
  id: string
  title: string
  description: string
  type: 'single' | 'multiple'
  options: string[]
  proposerId: string
  proposerLabel: string
  status: 'pending' | 'approved' | 'rejected'
  rejectReason: string
  reviewedAt: number | string
  createdAt: number | string
}

export interface PollPayload {
  title: string
  description: string
  type: 'single' | 'multiple'
  status?: 'draft' | 'active' | 'closed'
  options: string[]
  startAt?: number
  endAt?: number
  allowRevote?: boolean
  showResultsBeforeEnd?: boolean
  showVoterNames?: boolean
  minServerDays?: number
  maxInactiveDays?: number
  source?: string
  sourceLabel?: string
  tagColor?: string
}

export interface ProposalPayload {
  title: string
  description: string
  type: 'single' | 'multiple'
  options: string[]
}

export interface PollMeta {
  enabled: boolean
  proposalsEnabled: boolean
  minOptions: number
  maxOptions: number
  maxOptionTextLength: number
  proposalMaxOptions: number
  proposalMaxTitleLength: number
  proposalMaxDescriptionLength: number
  proposalMinRegisterDays: number
  proposalRequireTodayLogin: boolean
  proposalMaxPending: number
  riskEnabled: boolean
}

export interface Page<T> {
  records: T[]
  total: number
}

export interface SettingOption {
  label: string
  value: string
}

export type SettingFieldType = 'switch' | 'number' | 'text' | 'select' | 'tags'

export interface SettingField {
  key: string
  label: string
  type: SettingFieldType
  default?: unknown
  help?: string
  min?: number
  max?: number
  maxLength?: number
  options?: SettingOption[]
}

export interface SettingSection {
  code: string
  title: string
  description?: string
  fields: SettingField[]
}

export interface SettingSchema {
  version: number
  sections: SettingSection[]
}

export type SettingValues = Record<string, unknown>
