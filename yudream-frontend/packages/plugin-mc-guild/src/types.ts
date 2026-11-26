/** 公会列表/详情/排行榜的数据形状。长 ID 一律是字符串，禁止 Number() 转换。 */

export interface GuildSummary {
  id: string
  name: string
  tag: string
  leaderName: string
  level: number
  experience: number
  contribution: number
  memberCount: number
  slogan: string
  hasLogo: boolean
  /** 相对插件前缀的 LOGO 路径，例如 guilds/abc/logo；空串表示没有 LOGO。 */
  logoUrl: string
  createdAt: number
}

export interface GuildMemberView {
  uuid: string
  name: string
  rank: string
  /** 语义角色码：LEADER / OFFICER / MEMBER / NONE */
  role: string
  /** 按配置术语渲染的展示名（会长/副会长/成员……）。 */
  roleLabel: string
  contribution: number
  joinedAt: number
}

export interface GuildDetail {
  guild: GuildSummary
  members: GuildMemberView[]
  viewerRole: string
  viewerRoleTerm: string
  canEditLogo: boolean
}

export interface RankingEntry {
  rank: number
  guild: GuildSummary
}

export interface PageResult<T> {
  records: T[]
  total: number
  page: number
  size: number
}

export interface SiteMeta {
  title: string
  publicEnabled: boolean
  defaultSort: string
  terms: Record<string, string>
  logoUploadEnabled: boolean
}

export interface SortOption {
  value: string
  label: string
}

export interface OptionsView {
  sorts: SortOption[]
  terms: Record<string, string>
  defaultSort: string
}

export interface GuildBindingView {
  playerUuid: string
  playerName: string
  status: string
  statusLabel: string
  guildId: string
  requestedAt: number
  reviewedAt: number
}

export interface MyProfile {
  binding: GuildBindingView | null
  viewerUuid: string
  guilds: GuildSummary[]
}

export interface AdminBindingView extends GuildBindingView {
  userId: string
  reviewedBy: string
}

export interface AdminOverview {
  guildCount: number
  memberCount: number
  lastSyncedAt: number
  lastSyncOk: boolean
  lastSyncMessage: string
  lastSyncSource: string
  configuredSourceUrl: string
  syncIntervalMinutes: number
  pendingBindings: number
  approvedBindings: number
}

export interface GuildSettingsView {
  publicEnabled: boolean
  siteTitle: string
  defaultSort: string
  leaderTerm: string
  officerTerm: string
  memberTerm: string
  defaultRoleTerm: string
  leaderRanks: string[]
  officerRanks: string[]
  sourceUrl: string
  syncIntervalMinutes: number
  logoUploadEnabled: boolean
  bindingApprovalRequired: boolean
  logoMaxBytes: number
  logoMaxPixels: number
  logoAllowedTypes: string[]
  logoUploadRoles: string[]
  terms: Record<string, string>
}

export interface SyncResult {
  guildCount: number
  memberCount: number
  removed: number
  source: string
  syncedAt: number
  message: string
}
