import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import ts from 'typescript'

function moduleUrl(path, dependencies = {}) {
  let code = ts.transpileModule(readFileSync(new URL(path, import.meta.url), 'utf8'), { compilerOptions: { module: ts.ModuleKind.ESNext } }).outputText
  for (const [name, url] of Object.entries(dependencies)) code = code.replace(`from '${name}'`, `from '${url}'`)
  return `data:text/javascript;base64,${Buffer.from(code).toString('base64')}`
}
const clockUrl = moduleUrl('../src/utils/time.ts')
const { timestamp, time } = await import(clockUrl)
const { notificationSummary } = await import(moduleUrl('../src/utils/notification.ts', { './time': clockUrl }))

test('host Long strings and numeric milliseconds represent the same instant', () => {
  const milliseconds = 1793620111720
  assert.equal(timestamp(String(milliseconds)), milliseconds)
  assert.equal(time(String(milliseconds)), new Date(milliseconds).toLocaleString('zh-CN', { hour12: false }))
  assert.equal(new Date(timestamp(String(milliseconds))).toISOString(), '2026-11-02T11:48:31.720Z')
})
test('zero and invalid values never render as a date', () => {
  for (const value of ['0', 0, '', null, undefined, 'invalid', '9007199254740993', -1, NaN]) {
    assert.equal(timestamp(value), 0)
    assert.equal(time(value), '—')
  }
})
test('a paid order with notifiedAt="0" is still awaiting merchant delivery', () => {
  const order = { status: 'PAID', notifiedAt: '0', nextNotifyAt: '1793621094332', notifyAttempts: 5, notifyError: '回调连接失败' }
  const summary = notificationSummary(order)
  assert.ok(summary.includes('回调连接失败'))
  assert.ok(summary.includes('已尝试 5 次'))
  assert.ok(summary.includes('下次'))
  assert.ok(!summary.includes('已送达'))
})
test('only a positive delivery timestamp confirms delivery; exhausted attempts remain failures', () => {
  assert.match(notificationSummary({ status: 'PAID', notifiedAt: '1793620130425', notifyAttempts: 1 }), /^已送达/)
  assert.match(notificationSummary({ status: 'PAID', notifiedAt: '0', notifyAttempts: 12 }), /^重试已用尽/)
  assert.equal(notificationSummary({ status: 'PAYING', notifiedAt: '0' }), '等待支付')
})
