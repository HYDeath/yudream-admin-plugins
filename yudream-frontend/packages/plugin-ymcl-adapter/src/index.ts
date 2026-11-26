import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './styles.css'
import YmclConnectCard from './components/YmclConnectCard.vue'
import BundlesPage from './pages/BundlesPage.vue'
import DownloadSourcesPage from './pages/DownloadSourcesPage.vue'
import DownloadStatsPage from './pages/DownloadStatsPage.vue'
import ChromeHomePage from './pages/ChromeHomePage.vue'
import AnnouncementsPage from './pages/AnnouncementsPage.vue'
import ChromeThemePage from './pages/ChromeThemePage.vue'
import NavigationPage from './pages/NavigationPage.vue'
import OverviewPage from './pages/OverviewPage.vue'
import PacksPage from './pages/PacksPage.vue'
import PdsSettingsPage from './pages/PdsSettingsPage.vue'
import PdsCachePage from './pages/PdsCachePage.vue'
import ServersPage from './pages/ServersPage.vue'
import StatsPage from './pages/StatsPage.vue'

export const Overview = OverviewPage
export const Packs = PacksPage
export const Servers = ServersPage
export const Stats = StatsPage
export const ChromeHome = ChromeHomePage
export const Announcements = AnnouncementsPage
export const ChromeTheme = ChromeThemePage
export const Navigation = NavigationPage
export const Bundles = BundlesPage
export const DownloadSources = DownloadSourcesPage
export const DownloadStats = DownloadStatsPage
export const PdsSettings = PdsSettingsPage
export const PdsCache = PdsCachePage
export { YmclConnectCard }

export const routes = {
  Overview,
  Packs,
  Servers,
  Stats,
  ChromeHome,
  Announcements,
  ChromeTheme,
  Navigation,
  Bundles,
  'ymcl-adapter/Overview': OverviewPage,
  'ymcl-adapter/Packs': PacksPage,
  'ymcl-adapter/Servers': ServersPage,
  'ymcl-adapter/Stats': StatsPage,
  'ymcl-adapter/ChromeHome': ChromeHomePage,
  'ymcl-adapter/Announcements': AnnouncementsPage,
  'ymcl-adapter/ChromeTheme': ChromeThemePage,
  'ymcl-adapter/Navigation': NavigationPage,
  'ymcl-adapter/Bundles': BundlesPage,
  'ymcl-adapter/DownloadSources': DownloadSourcesPage,
  'ymcl-adapter/DownloadStats': DownloadStatsPage,
  'ymcl-adapter/PdsSettings': PdsSettingsPage,
  'ymcl-adapter/PdsCache': PdsCachePage,
  'ymcl-adapter/YmclConnectCard': YmclConnectCard,
}

export default defineYuDreamPlugin({
  routes,
})
