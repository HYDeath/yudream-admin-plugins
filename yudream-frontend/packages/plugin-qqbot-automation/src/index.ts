import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './styles.css'
import QqbotAutomationPlugin from './QqbotAutomationPlugin.vue'
import PoliciesPage from './pages/PoliciesPage.vue'
import MediaJobsPage from './pages/MediaJobsPage.vue'
import ActivityPage from './pages/ActivityPage.vue'
import ActivitySettingsPage from './pages/ActivitySettingsPage.vue'
import ActivityRunsPage from './pages/ActivityRunsPage.vue'
import ReportsPage from './pages/ReportsPage.vue'
import MessagesPage from './pages/MessagesPage.vue'
export const Settings = QqbotAutomationPlugin
export const Policies = PoliciesPage
export const MediaJobs = MediaJobsPage
export const Activity = ActivityPage
export const ActivitySettings = ActivitySettingsPage
export const ActivityRuns = ActivityRunsPage
export const Reports = ReportsPage
export const Messages = MessagesPage
export const routes = { Reports, Messages, 'qqbot-automation/Reports': Reports, 'qqbot-automation/Messages': Messages, Settings, Policies, MediaJobs, Activity, ActivitySettings, ActivityRuns,
  'qqbot-automation/Policies': Policies, 'qqbot-automation/MediaJobs': MediaJobs,
  'qqbot-automation/Activity': Activity, 'qqbot-automation/ActivitySettings': ActivitySettings,
  'qqbot-automation/ActivityRuns': ActivityRuns }

export default defineYuDreamPlugin({ routes, default: Settings })
