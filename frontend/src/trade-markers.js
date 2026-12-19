export const isBuy = side => ['BUY', 'LONG', 'CLOSE_SHORT'].includes(side)
const labels = { BUY: '买入', SELL: '卖出', LONG: '开多', SHORT: '开空', CLOSE_LONG: '平多', CLOSE_SHORT: '平空' }
export const tradeLabel = side => labels[side]

// 日期随窗口裁切，成交始终绑定原来的 K 线；同日同方向多次成交共用标签。
export function visibleTradeMarkers(bars, trades) {
  const indices = new Map(bars.map((bar, index) => [bar.date, index]))
  const groups = new Map()
  for (const trade of trades) {
    const index = indices.get(trade.date)
    if (index === undefined) continue
    const buy = isBuy(trade.side)
    const key = trade.date + (buy ? 'B' : 'S')
    if (!groups.has(key)) groups.set(key, { key, index, buy, trades: [] })
    groups.get(key).trades.push(trade)
  }
  return [...groups.values()]
}
