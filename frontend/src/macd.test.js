import { test } from 'node:test'
import assert from 'node:assert/strict'
import { calculateMacd, signedIndicator } from './macd.js'

test('MACD sign and direction follow consecutive closes, independently of the visible window', () => {
  const bars = [10, 9, 10, 11, 10].map(close => ({ close }))
  const series = calculateMacd(bars)
  assert.deepEqual(series.map(bar => bar.arrow), ['', '↓', '↑', '↑', '↓'])
  assert.ok(Math.abs(series[1].hist - (-0.1276353276)) < 1e-9)
  assert.ok(series[2].hist < 0 && series[4].hist > 0)
  assert.deepEqual(calculateMacd(bars.slice(0, 3)), series.slice(0, 3))
  assert.equal(signedIndicator(series[2].hist)[0], '-')
  assert.equal(signedIndicator(series[4].hist)[0], '+')
})

test('flat prices have zero MACD and no direction arrow', () => {
  for (const value of calculateMacd([{ close: 10 }, { close: 10 }])) {
    assert.equal(signedIndicator(value.hist), '0')
    assert.equal(value.arrow, '')
  }
})
