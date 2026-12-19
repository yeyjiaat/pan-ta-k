import { test } from 'node:test'
import assert from 'node:assert/strict'
import { chartIndicators, futuresPeriods } from './chart-indicators.js'
import { visibleTradeMarkers } from './trade-markers.js'
import { realizedReturnPct } from './trade-return.js'

test('期货均线仅计算 MA20 和 MA55，股票默认值不变', () => {
  const bars = Array.from({ length: 55 }, (_, i) => ({ close: i + 1, high: i + 2, low: i, volume: 10 }))
  const points = chartIndicators(bars, futuresPeriods)
  assert.deepEqual(points[53].ma, [44.5, null])
  assert.deepEqual(points[54].ma, [45.5, 28])
  assert.deepEqual(chartIndicators(bars).at(-1).ma, [53, 50.5, 45.5, 40.5, null])
})

test('开空和平多为卖出，平空和开多为买入，盈亏按方向计算', () => {
  const trades = ['SHORT', 'CLOSE_SHORT', 'LONG', 'CLOSE_LONG'].map((side, i) =>
    ({ side, date: i, amount: i % 2 ? 9500 : 10000 }))
  assert.deepEqual(visibleTradeMarkers(trades, trades).map(m => m.buy), [false, true, true, false])
  assert.equal(realizedReturnPct(trades[1], trades[0]), 5)
  assert.equal(realizedReturnPct(trades[3], trades[2]), -5)
  assert.equal(realizedReturnPct(trades[3], trades[0]), null)
})
