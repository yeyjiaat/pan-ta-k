// SVG 使用非等比缩放，鼠标的横纵坐标需按绘图区各自的比例换算。
export function chartPoint(clientX, clientY, bounds, viewBox) {
  return {
    x: (clientX - bounds.left) * viewBox.width / bounds.width,
    y: (clientY - bounds.top) * viewBox.height / bounds.height,
  }
}

function clampOffset(offset, total, count) {
  return Math.min(Math.max(0, total - count), Math.max(0, offset))
}

export function dragOffset(startOffset, distance, step, total, count) {
  return clampOffset(startOffset + Math.round(distance / step), total, count)
}

export function zoomWindow(total, count, offset, anchor, wheelDelta) {
  const factor = Math.exp(Math.max(-250, Math.min(250, wheelDelta)) * .002)
  const change = Math.max(1, Math.round(Math.abs(count * (factor - 1))))
  const nextCount = Math.min(total, Math.max(12, count + Math.sign(wheelDelta) * change))
  // 以指针下的时间位置为锚，缩放后尽量保留它在图表上的横坐标。
  const nextOffset = Math.round(offset + (count - nextCount) * (1 - anchor))
  return { count: nextCount, offset: clampOffset(nextOffset, total, nextCount) }
}
