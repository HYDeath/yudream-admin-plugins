import type { WalletRechargeResult } from '../types'

/** Submit provider fields without executing returned HTML or scripts in the host. */
export function openRechargePayment(result: WalletRechargeResult) {
  if (result.payloadType !== 'HTML_FORM' || !result.payPayload?.trim()) {
    throw new Error('当前订单没有可用的网页支付信息，请联系管理员检查支付渠道')
  }
  const payload = new DOMParser().parseFromString(result.payPayload, 'text/html')
  if (payload.forms.length !== 1) throw new Error('支付表单无效，请联系管理员检查支付渠道')
  const source = payload.forms[0]
  let action: URL
  try {
    action = new URL(source.getAttribute('action') || '')
  }
  catch {
    throw new Error('支付地址无效，请联系管理员检查支付渠道')
  }
  if (action.protocol !== 'https:' || action.username || action.password) {
    throw new Error('支付地址必须为有效的 HTTPS 地址')
  }
  const method = (source.getAttribute('method') || 'get').toLowerCase()
  if (!['get', 'post'].includes(method)) throw new Error('支付表单提交方式无效')
  const form = document.createElement('form')
  form.action = action.href
  form.method = method
  form.target = '_self'
  form.acceptCharset = 'UTF-8'
  form.hidden = true
  const fields: HTMLInputElement[] = []
  for (const input of source.querySelectorAll<HTMLInputElement>('input[type="hidden"][name]')) {
    // Reuse only the provider's hidden transport fields, stripping event and form attributes.
    const field = input.cloneNode(false) as HTMLInputElement
    for (const attribute of Array.from(field.attributes)) field.removeAttribute(attribute.name)
    field.type = 'hidden'
    field.name = input.getAttribute('name') || ''
    field.value = input.getAttribute('value') || ''
    fields.push(field)
  }
  if (!fields.length) throw new Error('支付表单缺少订单信息')
  form.append(...fields)
  document.body.append(form)
  try {
    // Avoid provider fields named "submit" shadowing the native method.
    HTMLFormElement.prototype.submit.call(form)
  }
  finally {
    Element.prototype.remove.call(form)
  }
}
