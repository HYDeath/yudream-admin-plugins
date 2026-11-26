import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import Merchants from './pages/MerchantsPage.vue'
import Orders from './pages/OrdersPage.vue'
import Integration from './pages/IntegrationPage.vue'

export { Merchants, Orders, Integration }
export const routes = { 'yudream-epay/Merchants': Merchants, 'yudream-epay/Orders': Orders, 'yudream-epay/Integration': Integration }
export default defineYuDreamPlugin({ routes, default: Merchants })
