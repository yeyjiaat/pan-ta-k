// 个人训练采用全仓买卖，每次卖出与成交序列中紧邻的买入配对；同日多笔也按顺序计算。
export function realizedReturnPct(trade, previous) {
  if (trade.side !== 'SELL' || previous?.side !== 'BUY') return null
  if (!Number.isFinite(previous.amount) || previous.amount <= 0 || !Number.isFinite(trade.amount)) return null
  return (trade.amount - previous.amount) / previous.amount * 100
}
