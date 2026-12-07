import { test } from 'node:test'
import assert from 'node:assert/strict'
import { visibleTradeMarkers } from './trade-markers.js'

test('在当前K线日期定位每笔成交，平移后移除窗口外成交，同日两方向分开显示', () => {
  const bars = [{ date: '2025-01-02' }, { date: '2025-01-03' }]
  const buy = { date: bars[0].date, side: 'BUY', price: 8 }
  const sell = { date: bars[0].date, side: 'SELL', price: 8.1 }
  const pending = { date: bars[1].date, side: 'BUY', price: 8.3 }
  const trades = [buy, sell, buy, pending]
  const groups = visibleTradeMarkers(bars, trades)
  assert.deepEqual(groups.map(m => [m.buy, m.index, m.trades.length]), [[true,0,2],[false,0,1],[true,1,1]])
  assert.deepEqual(visibleTradeMarkers(bars.slice(1), trades).map(m => m.trades), [[pending]])
})
