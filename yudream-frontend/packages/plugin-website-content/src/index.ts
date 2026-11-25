import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import Lotteries from './Lotteries.vue'
export { Lotteries }
export const routes = { Lotteries, 'website-content/Lotteries': Lotteries }
export default defineYuDreamPlugin({ routes, default: Lotteries })
