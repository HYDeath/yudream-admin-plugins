import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import ts from 'typescript'

const source = readFileSync(new URL('../src/utils/time.ts', import.meta.url), 'utf8')
const code = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext } }).outputText
const { formatTime } = await import(`data:text/javascript;base64,${Buffer.from(code).toString('base64')}`)
test('host string timestamps display in the browser local timezone', () => {
  const milliseconds = 1793620111720
  assert.equal(formatTime(String(milliseconds)), new Date(milliseconds).toLocaleString('zh-CN', { hour12: false }))
  assert.equal(formatTime(String(milliseconds)), formatTime(milliseconds))
})
test('unpaid and invalid dates have a neutral placeholder', () => {
  for (const value of ['0', 0, null, undefined, '', -1, 'not-a-time', NaN]) assert.equal(formatTime(value), '—')
})
