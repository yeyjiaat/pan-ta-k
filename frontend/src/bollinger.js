// BOLL(20, 2) 使用截至当前 K 线的收盘价和总体标准差。
export function bollingerBands(candles, index) {
  const period = 20
  if (index + 1 < period) return [null, null, null]
  const window = candles.slice(index + 1 - period, index + 1)
  const middle = window.reduce((sum, bar) => sum + bar.close, 0) / period
  const variance = window.reduce((sum, bar) => sum + (bar.close - middle) ** 2, 0) / period
  const spread = 2 * Math.sqrt(variance)
  return [middle + spread, middle, middle - spread]
}
