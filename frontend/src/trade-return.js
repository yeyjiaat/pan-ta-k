// 各笔平仓与紧邻的开仓配对。期货以开仓名义金额为分母，空头收益方向相反。
export function realizedReturnPct(trade, previous) {
  const open = { SELL: 'BUY', CLOSE_LONG: 'LONG', CLOSE_SHORT: 'SHORT' }[trade.side]
  if (!open || previous?.side !== open) return null
  if (!Number.isFinite(previous.amount) || previous.amount <= 0 || !Number.isFinite(trade.amount)) return null
  const direction = open === 'SHORT' ? -1 : 1
  return direction * (trade.amount - previous.amount) / previous.amount * 100
}
