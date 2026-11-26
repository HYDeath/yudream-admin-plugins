import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import ts from 'typescript'

function codeUrl(code) {
  return `data:text/javascript;base64,${Buffer.from(code).toString('base64')}`
}
function moduleUrl(path, dependencies = {}) {
  let code = ts.transpileModule(readFileSync(new URL(path, import.meta.url), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
  }).outputText
  for (const [name, url] of Object.entries(dependencies)) code = code.replace(`from '${name}'`, `from '${url}'`)
  return codeUrl(code)
}
const rechargeUrl = moduleUrl('../src/utils/recharge.ts')
const { estimateRechargeAmount, rechargeAmountError, webPaymentProduct } = await import(rechargeUrl)
const rule = { assetCode: 'CNY', enabled: true, ratio: '1', minPayAmount: '1.00', maxPayAmount: '100.00' }

test('decimal estimates truncate like the server without binary floating point errors', () => {
  assert.equal(estimateRechargeAmount('0.1', '0.7', 2), '0.07')
  assert.equal(estimateRechargeAmount('10.19', '1.234', 2), '12.57')
  assert.equal(estimateRechargeAmount('19.99', '0.5', 0), '9')
  assert.equal(estimateRechargeAmount('0.01', 1e-7, 10), '0.0000000010')
  assert.equal(estimateRechargeAmount('9007199254740993.01', '1', 2), '9007199254740993.01')
})
test('empty, invalid, nonpositive and excess-precision amounts cannot create orders', () => {
  for (const value of ['', '-1', '0', '0.00', 'NaN', 'Infinity', '1e2', '10.123', '1.']) {
    assert.notEqual(rechargeAmountError(value, rule), '', value)
  }
})
test('server limits are inclusive and unusable exchange results are rejected', () => {
  assert.equal(rechargeAmountError('1.00', rule), '')
  assert.equal(rechargeAmountError('100.00', rule), '')
  assert.match(rechargeAmountError('0.99', rule), /不能小于/)
  assert.match(rechargeAmountError('100.01', rule), /不能大于/)
  assert.match(rechargeAmountError('1', { ...rule, enabled: false }), /未开启/)
  assert.match(rechargeAmountError('1', { ...rule, ratio: '0.001' }), /不足以兑换/)
})
test('web payments choose PAGE or WAP and exclude QR/app-only channels', () => {
  assert.equal(webPaymentProduct({ productTypes: ['APP', 'PAGE', 'WAP'] }), 'PAGE')
  assert.equal(webPaymentProduct({ productTypes: ['APP', 'WAP'] }), 'WAP')
  assert.equal(webPaymentProduct({ productTypes: ['FACE_TO_FACE', 'APP'] }), undefined)
})

const toastUrl = codeUrl(`export const useYdToast = () => ({ error: message => globalThis.walletTestState.errors.push(message), warning: message => globalThis.walletTestState.errors.push(message) });`)
const paymentUrl = codeUrl(`export function openRechargePayment(result) { globalThis.walletTestState.payments.push(result); if (globalThis.walletTestState.failPayment) throw Error('模拟支付跳转失败'); }`)
const apiUrl = moduleUrl('../src/api/wallet-api.ts')
const { useWalletPlugin } = await import(moduleUrl('../src/composables/useWalletPlugin.ts', {
  '@yudream/components': toastUrl,
  'vue': import.meta.resolve('vue'),
  '../api/wallet-api': apiUrl,
  '../utils/recharge': rechargeUrl,
  '../utils/recharge-payment': paymentUrl,
}))

async function fixture(overrides = {}) {
  const state = globalThis.walletTestState = { payments: [], errors: [], posts: [], gets: [], ...overrides }
  const asset = { code: 'CNY', name: '人民币', scale: 2, money: true, enabled: true, transferEnabled: true }
  const result = { outTradeNo: 'LOCAL_TEST_ORDER', assetCode: 'CNY', walletAmount: '10.00', payAmount: '10.00', payloadType: 'HTML_FORM', payPayload: '<form></form>' }
  const model = useWalletPlugin({
    account: { username: '本地测试', userId: '9007199254740993' },
    http: {
      async get(url) {
        state.gets.push(url)
        if (state.failLoad) throw Error('模拟加载失败')
        if (url.startsWith('/assets?')) return { records: [asset], total: 1 }
        if (url === '/me/balances') return [{ userId: '9007199254740993', assetCode: 'CNY', balance: '1.00' }]
        if (url === '/me/recharge/options') return { enabled: true, channels: [{ code: 'ALIPAY', name: '支付宝', enabled: true, productTypes: state.productTypes || ['PAGE', 'WAP'] }], assets: [asset], rules: [rule] }
        throw Error(`unexpected GET ${url}`)
      },
      async post(url, data) {
        state.posts.push({ url, data })
        if (state.pending) await state.pending
        if (state.failCreate) throw { response: { data: { message: '模拟渠道下单失败' } } }
        return result
      },
    },
  })
  await model.load('recharge')
  model.rechargeForm.payAmount = '10'
  return { model, state }
}

test('a recharge creates one self-owned order and hands that order to the payment gateway', async () => {
  const { model, state } = await fixture()
  const result = await model.submitRecharge()
  assert.equal(result.outTradeNo, 'LOCAL_TEST_ORDER')
  assert.equal(state.posts.length, 1)
  assert.equal(state.posts[0].url, '/me/recharges')
  assert.deepEqual(state.posts[0].data, { channelCode: 'ALIPAY', assetCode: 'CNY', payAmount: '10', productType: 'PAGE', remark: undefined })
  assert.equal(state.payments[0].outTradeNo, result.outTradeNo)
  assert.equal(model.saving, false)
  assert.equal(model.rechargeError, '')
  assert.ok(!state.gets.some(url => url.startsWith('/me/transactions')))
})
test('concurrent clicks cannot create duplicate orders; WAP-only channels work', async () => {
  let resolve
  const pending = new Promise(done => { resolve = done })
  const { model, state } = await fixture({ pending, productTypes: ['WAP'] })
  const first = model.submitRecharge()
  assert.equal(await model.submitRecharge(), null)
  assert.equal(state.posts.length, 1)
  assert.equal(model.saving, true)
  resolve()
  await first
  assert.equal(state.posts[0].data.productType, 'WAP')
  assert.equal(state.payments.length, 1)
})
test('gateway failure preserves the order and continue-payment does not create another', async () => {
  const { model, state } = await fixture({ failPayment: true })
  await model.submitRecharge()
  assert.match(model.rechargeError, /模拟支付跳转失败/)
  assert.equal(model.rechargeResult.outTradeNo, 'LOCAL_TEST_ORDER')
  state.failPayment = false
  assert.equal(model.continueRecharge(), true)
  assert.equal(model.rechargeError, '')
  assert.equal(state.posts.length, 1)
  assert.equal(state.payments.length, 2)
})
test('invalid amounts make no request, and backend failure retains form values', async () => {
  const { model, state } = await fixture({ failCreate: true })
  model.rechargeForm.payAmount = '100.01'
  await model.submitRecharge()
  assert.equal(state.posts.length, 0)
  model.rechargeForm.payAmount = '10'
  await model.submitRecharge()
  assert.equal(model.rechargeForm.payAmount, '10')
  assert.equal(model.rechargeError, '模拟渠道下单失败')
  assert.equal(state.payments.length, 0)
  assert.equal(model.saving, false)
})
test('loading failure stays distinguishable from unavailable recharge and can recover', async () => {
  const { model, state } = await fixture({ failLoad: true })
  assert.equal(model.rechargeOptions, null)
  assert.equal(model.loadError, '模拟加载失败')
  state.failLoad = false
  await model.load('recharge')
  assert.equal(model.loadError, '')
  assert.equal(model.hasRecharge, true)
})
