import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './styles.css'
import QueryPage from './pages/QueryPage.vue'
import SettingsPage from './pages/SettingsPage.vue'

export const Query = QueryPage
export const Settings = SettingsPage
export const routes = { Query, Settings, 'game-assistant/Query': Query, 'game-assistant/Settings': Settings }
export default defineYuDreamPlugin({ routes, default: Query })
