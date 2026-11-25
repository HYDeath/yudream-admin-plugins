import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './style.css'
import Use from './pages/UsePage.vue'
import Settings from './pages/SettingsPage.vue'
import Bindings from './pages/BindingsPage.vue'
export { Use, Settings, Bindings }
export const routes = { Use, Settings, Bindings, 'bilibili-triple/Use': Use, 'bilibili-triple/Settings': Settings, 'bilibili-triple/Bindings': Bindings }
export default defineYuDreamPlugin({ routes, default: Use })
