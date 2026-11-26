import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './styles.css'
import GuildsPage from './pages/GuildsPage.vue'
import MyGuildPage from './pages/MyGuildPage.vue'
import RankingsPage from './pages/RankingsPage.vue'
import SyncPage from './pages/SyncPage.vue'
import BindingsPage from './pages/BindingsPage.vue'
import SettingsPage from './pages/SettingsPage.vue'
import PublicGuildsPage from './pages/PublicGuildsPage.vue'

export const Guilds = GuildsPage
export const MyGuild = MyGuildPage
export const Rankings = RankingsPage
export const Sync = SyncPage
export const Bindings = BindingsPage
export const Settings = SettingsPage
export const PublicGuilds = PublicGuildsPage

export const routes = {
  Guilds: GuildsPage,
  MyGuild: MyGuildPage,
  Rankings: RankingsPage,
  Sync: SyncPage,
  Bindings: BindingsPage,
  Settings: SettingsPage,
  PublicGuilds: PublicGuildsPage,
  'mc-guild/Guilds': GuildsPage,
  'mc-guild/MyGuild': MyGuildPage,
  'mc-guild/Rankings': RankingsPage,
  'mc-guild/Sync': SyncPage,
  'mc-guild/Bindings': BindingsPage,
  'mc-guild/Settings': SettingsPage,
  'mc-guild/PublicGuilds': PublicGuildsPage,
}

export default defineYuDreamPlugin({
  routes,
  default: GuildsPage,
})
