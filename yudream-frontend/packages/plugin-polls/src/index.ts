import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './styles.css'
import PollsPlugin from './PollsPlugin.vue'

export const List = PollsPlugin
export const Propose = PollsPlugin
export const Admin = PollsPlugin
export const AdminProposals = PollsPlugin
export const AdminSettings = PollsPlugin

export const routes = {
  List,
  Propose,
  Admin,
  AdminProposals,
  AdminSettings,
  'polls/List': List,
  'polls/Propose': Propose,
  'polls/Admin': Admin,
  'polls/AdminProposals': AdminProposals,
  'polls/AdminSettings': AdminSettings,
}

export default defineYuDreamPlugin({
  routes,
  default: List,
})
