import type { WalletPaymentChannel, WalletRechargeRule } from '../types'

export function webPaymentProduct(channel?: WalletPaymentChannel) {
  return ['PAGE', 'WAP'].find(type => channel?.productTypes.includes(type))
}

/** Match the server's decimal arithmetic and RoundingMode.DOWN. */
function decimal(value: string | number) {
  const match = /^(\d+)(?:\.(\d+))?(?:e([+-]?\d+))?$/i.exec(String(value))
  if (!match || match[0].length > 100) return null
  const exponent = Number(match[3] || 0)
  if (Math.abs(exponent) > 100) return null
  const scale = (match[2]?.length || 0) - exponent
  const units = BigInt(match[1] + (match[2] || ''))
  return scale < 0 ? { units: units * 10n ** BigInt(-scale), scale: 0 } : { units, scale }
}

export function estimateRechargeAmount(amount: string, ratio: string | number, scale: number) {
  const pay = decimal(amount)
  const rate = decimal(ratio)
  if (!pay || !rate || !Number.isInteger(scale) || scale < 0 || scale > 18) return '0'
  const units = pay.units * rate.units * 10n ** BigInt(scale) / 10n ** BigInt(pay.scale + rate.scale)
  const digits = units.toString().padStart(scale + 1, '0')
  return scale ? `${digits.slice(0, -scale)}.${digits.slice(-scale)}` : digits
}

function compareAmount(amount: string, other: string | number) {
  const left = decimal(amount)
  const right = decimal(other)
  if (!left || !right) return 0
  const difference = left.units * 10n ** BigInt(right.scale) - right.units * 10n ** BigInt(left.scale)
  return difference < 0n ? -1 : difference > 0n ? 1 : 0
}

export function rechargeAmountError(amount: string, rule?: WalletRechargeRule, scale = 2) {
  const value = amount.trim()
  if (!value) return '请输入充值金额'
  if (value.length > 100 || !/^\d+(?:\.\d{1,2})?$/.test(value)) return '支付金额最多支持 2 位小数'
  if (compareAmount(value, 0) <= 0) return '支付金额必须大于 0'
  if (!rule?.enabled) return '该资产暂未开启充值'
  if (rule.minPayAmount != null && compareAmount(value, rule.minPayAmount) < 0) return `支付金额不能小于 ${rule.minPayAmount} 元`
  if (rule.maxPayAmount != null && compareAmount(String(rule.maxPayAmount), 0) > 0 && compareAmount(value, rule.maxPayAmount) > 0) return `支付金额不能大于 ${rule.maxPayAmount} 元`
  if (compareAmount(estimateRechargeAmount(value, rule.ratio, scale), 0) <= 0) return '当前金额不足以兑换到账资产，请增加充值金额'
  return ''
}
