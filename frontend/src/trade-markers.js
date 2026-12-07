// 日期随窗口裁切，成交始终绑定原来的 K 线；同日同方向多次成交共用标签。
export function visibleTradeMarkers(bars, trades) {
  const indices = new Map(bars.map((bar, index) => [bar.date, index]))
  const groups = new Map()
  for (const trade of trades) {
    const index = indices.get(trade.date)
    if (index === undefined) continue
    const key = trade.date + trade.side
    if (!groups.has(key)) groups.set(key, { key, index, buy: trade.side === 'BUY', trades: [] })
    groups.get(key).trades.push(trade)
  }
  return [...groups.values()]
}
