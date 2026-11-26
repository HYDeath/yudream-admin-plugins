import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import 'virtual:uno.css'
import './styles.css'
import RegisterFormPanel from './components/RegisterForm.vue'
import AdminPage from './pages/AdminPage.vue'

export const Admin = AdminPage
export const RegisterForm = RegisterFormPanel

export const routes = {
  Admin,
  RegisterForm,
  // 宿主注册页按 `{methodCode}/RegisterForm` 解析（methodCode = geetest）
  'geetest/RegisterForm': RegisterForm,
  'geetest-captcha/RegisterForm': RegisterForm,
  'geetest-captcha/Admin': Admin,
}

export default defineYuDreamPlugin({
  routes,
  default: Admin,
})
