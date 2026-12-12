import test from 'node:test'
import assert from 'node:assert/strict'
import { realizedReturnPct } from './trade-return.js'

test('旧成交按顺序配对，分别显示每笔卖出的盈利、亏损和持平', () => {
  const trades = [1000, 1100, 900, 855, 800, 800, 500].map((amount, i) => ({
    date: '2026-12-08', side: i % 2 === 0 ? 'BUY' : 'SELL', amount,
  }))
  assert.deepEqual(trades.map((t, i) => realizedReturnPct(t, trades[i - 1])), [null, 10, null, -5, null, 0, null])
})

test('缺少有效买入成本时不显示虚构的盈亏', () => {
  const sell = { side: 'SELL', amount: 10 }
  for (const previous of [undefined, sell, { side: 'BUY', amount: 0 }]) {
    assert.equal(realizedReturnPct(sell, previous), null)
  }
})
