import { test } from 'node:test'
import assert from 'node:assert/strict'
import { sortStrategyRuns } from './strategy-sort.js'

const a = { wins: 3, closed: 10, returnPct: -10 }
const b = { wins: 1, closed: 2, returnPct: 2 }
const c = { wins: 4, closed: 8, returnPct: -2 }
const missing = { wins: 0, closed: 0, returnPct: null }
const rows = [missing, c, a, b]

test('逐笔胜率按比例升降序，同值稳定，无平仓置底', () => {
  assert.deepEqual(sortStrategyRuns(rows, 'winRate', 'ascending'), [a, c, b, missing])
  assert.deepEqual(sortStrategyRuns(rows, 'winRate', 'descending'), [c, b, a, missing])
})

test('组合收益按带符号数值排序，两种方向都保留原列表', () => {
  assert.deepEqual(sortStrategyRuns(rows, 'returnPct', 'ascending'), [a, c, b, missing])
  assert.deepEqual(sortStrategyRuns(rows, 'returnPct', 'descending'), [b, c, a, missing])
  assert.deepEqual(rows, [missing, c, a, b])
})
