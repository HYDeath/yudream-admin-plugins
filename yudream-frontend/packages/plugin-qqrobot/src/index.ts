import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './style.css'
import BindSettingsPage from './pages/BindSettingsPage.vue'
import BindingsPage from './pages/BindingsPage.vue'
import BotSettingsPage from './pages/BotSettingsPage.vue'
import BridgePage from './pages/BridgePage.vue'
import CommandsPage from './pages/CommandsPage.vue'
import GroupsPage from './pages/GroupsPage.vue'
import MarketPage from './pages/MarketPage.vue'
import PreviewPage from './pages/PreviewPage.vue'
import TemplatesPage from './pages/TemplatesPage.vue'
import SchedulesPage from './pages/SchedulesPage.vue'

export const BindSettings = BindSettingsPage
export const Bindings = BindingsPage
export const BotSettings = BotSettingsPage
export const Commands = CommandsPage
export const Groups = GroupsPage
export const Market = MarketPage
export const Bridge = BridgePage
export const Preview = PreviewPage
export const Templates = TemplatesPage
export const Schedules = SchedulesPage

export const routes = {
  BindSettings,
  Bindings,
  BotSettings,
  Commands,
  Groups,
  Market,
  Bridge,
  Preview,
  Templates,
  Schedules,
  'qqrobot/BindSettings': BindSettings,
  'qqrobot/Bindings': Bindings,
  'qqrobot/BotSettings': BotSettings,
  'qqrobot/Commands': Commands,
  'qqrobot/Groups': Groups,
  'qqrobot/Schedules': Schedules,
  'qqrobot/Market': Market,
  'qqrobot/Bridge': Bridge,
  'qqrobot/Preview': Preview,
  'qqrobot/Templates': Templates,
}

export default defineYuDreamPlugin({ routes, default: BindSettings })
