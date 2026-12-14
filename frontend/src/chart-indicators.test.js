import test from 'node:test'
import assert from 'node:assert/strict'
import { chartIndicators, atrStop } from './chart-indicators.js'

function candles(closes) {
  return closes.map((close, index) => ({
    date: 'D' + index, close, high: close + 1, low: close - 1, volume: index * 10,
  }))
}

test('MA60 和两条均量线按完整历史计算，周期不足留空，零量也参与平均', () => {
  const points = chartIndicators(candles(Array.from({ length: 61 }, (_, i) => i + 1)))
  assert.deepEqual(points[3].volumeMA, [null, null])
  assert.deepEqual(points[4].volumeMA, [20, null])
  assert.deepEqual(points[9].volumeMA, [70, 45])
  assert.equal(points[58].ma[4], null)
  assert.deepEqual(points[59].ma, [58, 55.5, 50.5, 45.5, 30.5])
  assert.equal(points[60].ma[4], 31.5)
})

test('RSI 用 14 次涨跌初始化并按 Wilder 递推，横盘、单边和阈值正确', () => {
  const rising = Array.from({ length: 15 }, (_, i) => i + 1)
  const points = chartIndicators(candles([...rising, 14]))
  assert.equal(points[13].rsi, null)
  assert.equal(points[14].rsi, 100)
  assert.equal(points[14].zone, '超买')
  assert.ok(Math.abs(points[15].rsi - 100 * 13 / 14) < 1e-9)
  const last = chartIndicators(candles(rising.reverse())).at(-1)
  assert.equal(last.rsi, 0)
  assert.equal(last.zone, '超卖')
  const flat = chartIndicators(candles(Array(16).fill(10))).at(-1)
  assert.equal(flat.rsi, 50)
  assert.equal(flat.zone, '')
})

test('ATR 包含跳空，按 14 根真实波幅均值初始化，止损随倍数变化', () => {
  const points = chartIndicators(candles([...Array(14).fill(10), 16, 9]))
  assert.equal(points[12].atr, null)
  assert.equal(points[13].atr, 2)
  assert.equal(points[14].atr, (2 * 13 + 7) / 14)
  assert.equal(points[15].atr, (points[14].atr * 13 + 8) / 14)
  assert.deepEqual(atrStop(10, 2, 1.5), { distance: 3, price: 7 })
  assert.deepEqual(atrStop(10, 2, 2), { distance: 4, price: 6 })
  assert.deepEqual(atrStop(10, null, 2), { distance: null, price: null })
  assert.deepEqual(atrStop(3, 2, 2), { distance: 4, price: null })
})

test('顶底背离只标在确认日，加入后续 K 线不会改写历史', () => {
  const trend = [...Array.from({ length: 15 }, (_, i) => i + 10), 22, 21, 23, 25, 24, 23]
  for (const [closes, kind] of [[trend, '顶背离'], [trend.map(v => 40 - v), '底背离']]) {
    const bars = candles(closes)
    const points = chartIndicators(bars)
    assert.ok(points.slice(0, -1).every(p => !p.divergence))
    assert.deepEqual(points.at(-1).divergence, { kind, from: 'D14', pivot: 'D18' })
    for (let n = 1; n <= bars.length; n++) {
      assert.deepEqual(chartIndicators(bars.slice(0, n)), points.slice(0, n))
    }
  }
  assert.equal(chartIndicators(candles([...trend.slice(0, -1), 26])).at(-1).divergence, null)
})

test('价格的小数误差不会让恰好 70 或 30 的 RSI 漏报', () => {
  const upper = chartIndicators(candles([10, 10.07, ...Array(13).fill(10.04)]))
  const lower = chartIndicators(candles([10, 10.3, ...Array(13).fill(9.6)]))
  assert.equal(upper.at(-1).zone, '超买')
  assert.equal(lower.at(-1).zone, '超卖')
})
