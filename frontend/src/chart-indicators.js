export const pricePeriods = [5, 10, 20, 30, 60]
export const futuresPeriods = [20, 55]
export const volumePeriods = [5, 10]
const period = 14

function average(bars, index, count, field) {
  if (index + 1 < count) return null
  let sum = 0
  for (let i = index + 1 - count; i <= index; i++) sum += bars[i][field]
  return sum / count
}

// 价格拐点左右各看两根，只在右侧第二根收盘后产生信号，避免盲盘提前显示。
function confirmDivergence(points, pivots) {
  const center = points.length - 3
  if (center < period) return null
  const pivot = points[center]
  const neighbors = [-2, -1, 1, 2].map(offset => points[center + offset].close)
  const peak = pivot.close > Math.max(...neighbors)
  if (!peak && pivot.close >= Math.min(...neighbors)) return null

  const kind = peak ? '顶背离' : '底背离'
  const previous = pivots[kind]
  pivots[kind] = pivot
  if (!previous) return null
  const diverges = peak
    ? pivot.close > previous.close && pivot.rsi < previous.rsi
    : pivot.close < previous.close && pivot.rsi > previous.rsi
  return diverges ? { kind, from: previous.date, pivot: pivot.date } : null
}

// 先对全部已揭示行情计算，再按可见窗口裁切，拖动和缩放不会重置指标。
export function chartIndicators(bars, periods = pricePeriods) {
  const points = []
  const pivots = {}
  let gain = 0
  let loss = 0
  let atr = 0
  for (const [index, bar] of bars.entries()) {
    const previous = bars[index - 1]?.close ?? bar.close
    const change = bar.close - previous
    // TR 包含隔夜跳空。首根以高低差计算，RSI 则需要 14 次收盘价变化。
    const range = Math.max(bar.high, previous) - Math.min(bar.low, previous)
    if (index < period) {
      atr += range
      if (index === period - 1) atr /= period
    } else {
      atr = (atr * (period - 1) + range) / period
    }
    if (index <= period) {
      gain += Math.max(0, change)
      loss += Math.max(0, -change)
      if (index === period) {
        gain /= period
        loss /= period
      }
    } else {
      gain = (gain * (period - 1) + Math.max(0, change)) / period
      loss = (loss * (period - 1) + Math.max(0, -change)) / period
    }
    let rsi = null
    let zone = ''
    if (index >= period) {
      // 消除小数收盘价相减带来的浮点尾差，确保阈值和相等拐点判断一致。
      rsi = gain + loss === 0 ? 50 : Number((100 * gain / (gain + loss)).toFixed(10))
      if (rsi >= 70) zone = '超买'
      if (rsi <= 30) zone = '超卖'
    }
    const point = {
      ...bar, rsi, zone, atr: index >= period - 1 ? atr : null,
      ma: periods.map(count => average(bars, index, count, 'close')),
      volumeMA: volumePeriods.map(count => average(bars, index, count, 'volume')),
    }
    points.push(point)
    point.divergence = confirmDivergence(points, pivots)
  }
  return points
}

export function atrStop(close, atr, multiple) {
  if (atr == null) return { distance: null, price: null }
  const distance = atr * multiple
  return { distance, price: close > distance ? close - distance : null }
}
