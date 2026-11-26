import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './styles.css'
import AiChatbotPlugin from './AiChatbotPlugin.vue'
import StickersPage from './pages/StickersPage.vue'
import MediaSettingsPage from './pages/MediaSettingsPage.vue'
import MemoryProfilesPage from './pages/MemoryProfilesPage.vue'
import UserProfileWorkbenchPage from './pages/UserProfileWorkbenchPage.vue'
import KnowledgePage from './pages/KnowledgePage.vue'
import KnowledgeSettingsPage from './pages/KnowledgeSettingsPage.vue'
import TriggerTracesPage from './pages/TriggerTracesPage.vue'
import TriggerTraceDetailPage from './pages/TriggerTraceDetailPage.vue'
import LifeStatePage from './pages/LifeStatePage.vue'
import LifeStateSettingsPage from './pages/LifeStateSettingsPage.vue'

export const Stickers = StickersPage
export const MediaSettings = MediaSettingsPage
export const Settings = AiChatbotPlugin
export const MemoryProfiles = MemoryProfilesPage
export const UserProfileWorkbench = UserProfileWorkbenchPage
export const Knowledge = KnowledgePage
export const KnowledgeSettings = KnowledgeSettingsPage
export const TriggerTraces = TriggerTracesPage
export const TriggerTraceDetail = TriggerTraceDetailPage
export const LifeState = LifeStatePage
export const LifeStateSettings = LifeStateSettingsPage
export const routes = { LifeState, LifeStateSettings, 'ai-chatbot/LifeState': LifeState, 'ai-chatbot/LifeStateSettings': LifeStateSettings, TriggerTraces, TriggerTraceDetail, 'ai-chatbot/TriggerTraces': TriggerTraces, 'ai-chatbot/TriggerTraceDetail': TriggerTraceDetail, Knowledge, KnowledgeSettings, 'ai-chatbot/Knowledge': Knowledge, 'ai-chatbot/KnowledgeSettings': KnowledgeSettings, Stickers, MediaSettings, 'ai-chatbot/Stickers': Stickers, 'ai-chatbot/MediaSettings': MediaSettings, Settings, MemoryProfiles, UserProfileWorkbench, 'ai-chatbot/Settings': Settings, 'ai-chatbot/MemoryProfiles': MemoryProfiles, 'ai-chatbot/UserProfileWorkbench': UserProfileWorkbench }

export default defineYuDreamPlugin({ routes, default: Settings })
