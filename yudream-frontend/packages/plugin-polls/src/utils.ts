export type EpochValue = number | string | null | undefined

function epochMillis(epoch: EpochValue) {
  if (epoch === null || epoch === undefined || epoch === '') {
    return 0
  }
  const milliseconds = typeof epoch === 'number' ? epoch : Number(epoch)
  return Number.isFinite(milliseconds) && milliseconds > 0 ? milliseconds : 0
}

export function hasEpoch(epoch: EpochValue) {
  return epochMillis(epoch) > 0
}

export function percentageForVotes(votes: number | string, total: number | string) {
  const voteCount = Number(votes)
  const totalVotes = Number(total)
  if (!Number.isFinite(voteCount) || !Number.isFinite(totalVotes) || voteCount < 0 || totalVotes <= 0) {
    return '0.00'
  }
  return ((voteCount / totalVotes) * 100).toFixed(2)
}

function dateFromEpoch(epoch: EpochValue) {
  const milliseconds = epochMillis(epoch)
  if (!milliseconds) {
    return null
  }
  const date = new Date(milliseconds)
  return Number.isNaN(date.getTime()) ? null : date
}

export function formatTime(epoch: EpochValue) {
  const date = dateFromEpoch(epoch)
  if (!date) {
    return ''
  }
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function formatDate(epoch: EpochValue) {
  const date = dateFromEpoch(epoch)
  if (!date) {
    return ''
  }
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

/** <input type="datetime-local"> 与 epoch 毫秒互转（本地时区）。 */
export function toDateTimeInput(epoch: EpochValue) {
  const date = dateFromEpoch(epoch)
  if (!date) {
    return ''
  }
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function fromDateTimeInput(text: string) {
  if (!text) {
    return 0
  }
  const parsed = new Date(text).getTime()
  return Number.isNaN(parsed) ? 0 : parsed
}

export function pollStatusMeta(status: string) {
  switch (status) {
    case 'draft':
      return { label: '草稿', variant: 'outline' as const }
    case 'closed':
      return { label: '已结束', variant: 'secondary' as const }
    default:
      return { label: '进行中', variant: 'default' as const }
  }
}

export function proposalStatusMeta(status: string) {
  switch (status) {
    case 'approved':
      return { label: '已通过', variant: 'default' as const }
    case 'rejected':
      return { label: '已驳回', variant: 'secondary' as const }
    default:
      return { label: '待审核', variant: 'outline' as const }
  }
}

export function typeLabel(type: string) {
  return type === 'multiple' ? '多选' : '单选'
}
