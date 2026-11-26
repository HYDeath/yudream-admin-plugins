import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import Changelogs from './Changelogs.vue'
import Lotteries from './Lotteries.vue'
export { Changelogs, Lotteries }
export const routes = { Lotteries, Changelogs, 'website-content/Lotteries': Lotteries, 'website-content/Changelogs': Changelogs }
export default defineYuDreamPlugin({ routes, default: Lotteries })
