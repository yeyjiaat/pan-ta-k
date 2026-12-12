import test from 'node:test'
import assert from 'node:assert/strict'
import { bollingerBands } from './bollinger.js'

test('布林带使用最近20个收盘价，不受后续价格影响', () => {
  const candles = Array.from({ length: 21 }, (_, i) => ({ close: i + 1 }))
  assert.deepEqual(bollingerBands(candles, 18), [null, null, null])
  assert.deepEqual(bollingerBands(candles, 20), [11.5 + 2 * Math.sqrt(33.25), 11.5, 11.5 - 2 * Math.sqrt(33.25)])
  candles[20].close = 900
  assert.equal(bollingerBands(candles, 19)[1], 10.5)
  assert.deepEqual(bollingerBands(Array(20).fill({close: 10}), 19), [10, 10, 10])
})
