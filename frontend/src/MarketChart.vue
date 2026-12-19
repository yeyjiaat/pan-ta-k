<script setup>
import { computed, ref, watch } from 'vue'
import { chartPoint, dragOffset, zoomWindow } from './chart-window.js'

import { tradeLabel, visibleTradeMarkers } from './trade-markers.js'
import { atrStop, chartIndicators, futuresPeriods, pricePeriods, volumePeriods } from './chart-indicators.js'
import { bollingerBands } from './bollinger.js'
import { calculateMacd, signedIndicator } from './macd.js'

const props = defineProps({
  candles: { type: Array, required: true },
  trades: { type: Array, default: () => [] },
  focusedTrade: Object,
  futures: Boolean,
})
const atrMultiple = ref(2)
const periods = computed(() => props.futures ? futuresPeriods : pricePeriods)
const plotBottom = computed(() => props.futures ? 440 : 612)
const viewHeight = computed(() => plotBottom.value + 28)
const rsiY = value => 537 - value * .7
const colors = ['#58dcc8', '#f0b96d', '#a4aff6', '#e296c1', '#f3dc78']
const overlay = ref('ma')
const overlayLabels = computed(() => overlay.value === 'ma'
  ? periods.value.map(period => 'MA' + period)
  : ['上轨', '中轨', '下轨'])
const up = '#f27b71'
const down = '#4ec1a2'
const visibleCount = ref(300)
const endOffset = ref(0)
const hover = ref(null)
const drag = ref(null)
const left = 16
const chartSvg = ref(null)
const width = ref(930)
const scale = ref(1)
const right = computed(() => width.value - 76 / scale.value)
const fontSize = computed(() => Math.min(17, 13 / scale.value))

// 根据副图数量确定画布高度，宽度按容器比例换算，文字和标记等比绘制。
watch(chartSvg, (element, _, onCleanup) => {
  if (!element) return
  const observer = new ResizeObserver(([entry]) => {
    const box = entry.contentRect
    if (!box.width || !box.height) return
    scale.value = box.height / viewHeight.value
    width.value = box.width / scale.value
    hover.value = null
  })
  observer.observe(element)
  onCleanup(() => observer.disconnect())
})

watch([() => props.candles.length, () => props.candles[0]?.date], ([length, date], [previousLength, previousDate]) => {
  hover.value = null
  if (date !== previousDate || length < previousLength) {
    endOffset.value = 0
  } else if (endOffset.value > 0) {
    // 逐根回放时，正在查看历史的用户留在原来的时间窗口。
    endOffset.value += length - previousLength
  }
})

const indicators = computed(() => {
  const macd = calculateMacd(props.candles)
  return chartIndicators(props.candles, periods.value).map((bar, index) => ({
    ...bar, ...macd[index], boll: bollingerBands(props.candles, index),
  }))
})

const geometry = computed(() => {
  const end = indicators.value.length - endOffset.value
  const bars = indicators.value.slice(Math.max(0, end - visibleCount.value), end)
  const bounds = bars.flatMap(bar => [bar.low, bar.high, ...bar[overlay.value].filter(value => value !== null)])
  const min = Math.min(...bounds)
  const max = Math.max(...bounds)
  const pad = Math.max((max - min) * .10, max * .005)
  const top = max + pad
  const bottom = min - pad
  const intervals = Math.max(1, Math.min(5, Math.floor((right.value - left) * scale.value / 55)))
  const step = (right.value - left) / bars.length
  const x = index => left + (index + .5) * step
  const y = price => 24 + 260 * (top - price) / (top - bottom)
  // 窗口外的大成交量也会影响均量线，纵轴须容纳当前可见的所有线值。
  const maxVol = Math.max(1, ...bars.flatMap(bar => [bar.volume, ...bar.volumeMA]))
  const volumeY = value => 357 - value / maxVol * 32
  const maxAtr = Math.max(0, ...bars.map(bar => bar.atr))
  const atrY = value => 610 - (maxAtr ? value / maxAtr * 41 : 0)
  const divergences = bars.flatMap((bar, index) => bar.divergence
    ? [{ ...bar.divergence, index, date: bar.date, rsi: bar.rsi }] : [])
  const maxMacd = Math.max(.000001, ...bars.flatMap(bar => [Math.abs(bar.hist), Math.abs(bar.dif), Math.abs(bar.signal)]))
  const macdY = value => 405 - value / maxMacd * 32
  const path = (read, scale) => {
    let started = false
    return bars.map((bar, index) => {
      const value = read(bar)
      if (value === null) return ''
      const command = started ? 'L' : 'M'
      started = true
      return `${command}${x(index)},${scale(value)}`
    }).join(' ')
  }
  return {
    bars, x, y, step, volumeY, macdY, maxAtr, divergences,
    priceTicks: Array.from({ length: 6 }, (_, i) => top - i * (top - bottom) / 5),
    dateTicks: [...new Set(Array.from({ length: intervals + 1 }, (_, i) => Math.round(i * (bars.length - 1) / intervals)))],
    overlays: overlayLabels.value.map((_, i) => path(bar => bar[overlay.value][i], y)),
    volumes: volumePeriods.map((_, i) => path(bar => bar.volumeMA[i], volumeY)),
    rsi: path(bar => bar.rsi, rsiY), atr: path(bar => bar.atr, atrY),
    dif: path(bar => bar.dif, macdY), signal: path(bar => bar.signal, macdY),
  }
})

const markers = computed(() => visibleTradeMarkers(geometry.value.bars, props.trades))

function focusOn(date) {
  const index = props.candles.findIndex(bar => bar.date === date)
  if (index < 0) return
  const count = Math.min(40, props.candles.length)
  visibleCount.value = count
  endOffset.value = Math.max(0, Math.min(props.candles.length - count,
    props.candles.length - index - Math.ceil(count / 2)))
  hover.value = null
}

defineExpose({ focusOn })

const active = computed(() => {
  const { bars, step } = geometry.value
  return hover.value ? bars[Math.floor((hover.value.x - left) / step)] ?? bars.at(-1) : bars.at(-1)
})
const stop = computed(() => atrStop(active.value?.close, active.value?.atr, atrMultiple.value))
const price = value => value == null ? '—' : value.toFixed(4).replace(/(\.\d{2}\d*?)0+$/, '$1')
const compact = new Intl.NumberFormat('zh-CN', { notation: 'compact', maximumFractionDigits: 1 })

function pointerPosition(event) {
  const svg = event.currentTarget
  return chartPoint(event.clientX, event.clientY, svg.getBoundingClientRect(), svg.viewBox.baseVal)
}

function updateHover(point) {
  hover.value = point.x >= left && point.x < right.value && point.y >= 24 && point.y <= plotBottom.value ? point : null
}

function movePointer(event) {
  const point = pointerPosition(event)
  if (drag.value) {
    if (event.pointerId !== drag.value.id) return
    const { startX, offset, step } = drag.value
    endOffset.value = dragOffset(offset, point.x - startX, step, props.candles.length, geometry.value.bars.length)
    return
  }
  updateHover(point)
}

function startDrag(event) {
  if (event.pointerType !== 'mouse' || event.button !== 0 || drag.value) return
  const { x } = pointerPosition(event)
  if (x < left || x > right.value) return
  event.currentTarget.setPointerCapture(event.pointerId)
  drag.value = { id: event.pointerId, startX: x, offset: endOffset.value, step: geometry.value.step }
  hover.value = null
}

function endDrag(event) {
  if (event.pointerId !== drag.value?.id) return
  drag.value = null
  if (event.type === 'pointerup') movePointer(event)
}

function zoom(event) {
  if (!event.ctrlKey) return
  event.preventDefault()
  if (drag.value || event.deltaY === 0) return
  const point = pointerPosition(event)
  const anchor = Math.min(1, Math.max(0, (point.x - left) / (right.value - left)))
  const delta = event.deltaY * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? 100 : 1)
  const { count, offset } = zoomWindow(props.candles.length, geometry.value.bars.length,
    endOffset.value, anchor, delta)
  visibleCount.value = count
  endOffset.value = offset
  updateHover(point)
}

function changeRange(value) {
  visibleCount.value = value
  endOffset.value = 0
  hover.value = null
}

function pan(direction) {
  endOffset.value = Math.min(Math.max(0, props.candles.length - visibleCount.value),
    Math.max(0, endOffset.value + direction * 20))
  hover.value = null
}
</script>

<template>
  <section class="chart-card" aria-label="日 K 线与技术指标">
    <div class="chart-header">
      <div><span class="chart-label">日线行情</span><span class="chart-tag" title="按住鼠标左键拖动，Ctrl＋滚轮缩放">日 K</span></div>
      <div class="chart-tools" role="group" aria-label="主图指标">
        <button :aria-pressed="overlay === 'ma'" :class="{selected: overlay === 'ma'}" @click="overlay = 'ma'">均线</button>
        <button :aria-pressed="overlay === 'boll'" :class="{selected: overlay === 'boll'}" @click="overlay = 'boll'">布林带</button>
      </div>
      <div class="chart-tools" aria-label="图表窗口">
        <button v-for="count in [40, 80, 300, Infinity]" :key="count" :class="{selected: visibleCount === count}"
                :aria-pressed="visibleCount === count" @click="changeRange(count)">{{ count === Infinity ? '全部' : count + ' 根' }}</button>
        <button aria-label="查看更早行情" title="查看更早行情" :disabled="endOffset >= candles.length - visibleCount" @click="pan(1)">‹</button>
        <button aria-label="查看更新行情" title="查看更新行情" :disabled="endOffset === 0" @click="pan(-1)">›</button>
      </div>
    </div>
    <div v-if="active" class="quote-row">
      <time>{{ active.date }}</time>
      <span>开 <b>{{ price(active.open) }}</b></span>
      <span>高 <b>{{ price(active.high) }}</b></span>
      <span>低 <b>{{ price(active.low) }}</b></span>
      <span>收 <b>{{ price(active.close) }}</b></span>
      <span>量 <b>{{ compact.format(active.volume) }}</b></span>
      <span v-for="(period, i) in volumePeriods" :key="period" :style="{color: colors[i]}">
        均量{{ period }} {{ active.volumeMA[i] == null ? '—' : compact.format(active.volumeMA[i]) }}
      </span>
    </div>
    <div v-if="active" class="averages">
      <span v-if="overlay === 'boll'">BOLL(20, 2)</span>
      <span v-for="(label, index) in overlayLabels" :key="label" :style="{color: colors[index]}">{{ label }} {{ price(active[overlay][index]) }}</span>
    </div>
    <div v-if="active" class="averages" :aria-label="futures ? '当前 K 线的 MACD 指标' : '当前 K 线的 MACD 和 RSI 指标'">
      <span :style="{color: active.hist < 0 ? down : active.hist > 0 ? up : undefined}">
        MACD <b>{{ signedIndicator(active.hist) }}</b> {{ active.arrow }}
      </span>
      <span :style="{color: colors[0]}">DIF {{ signedIndicator(active.dif) }}</span>
      <span :style="{color: colors[1]}">DEA {{ signedIndicator(active.signal) }}</span>
      <span v-if="!futures" class="rsi-value">RSI(14) {{ active.rsi?.toFixed(2) ?? '—' }}
        <b v-if="active.zone" :style="{ color: active.zone === '超买' ? up : down }">{{ active.zone }}</b>
      </span>
      <span v-if="!futures && active.divergence" class="divergence-info">
        {{ active.divergence.kind }}确认 · {{ active.divergence.from }} → {{ active.divergence.pivot }}
      </span>
    </div>
    <div v-if="active && !futures" class="averages atr-row">
      <span>ATR(14) <b>{{ price(active.atr) }}</b></span>
      <label>止损距离
        <select v-model.number="atrMultiple" aria-label="ATR 止损倍数">
          <option v-for="factor in [1, 1.5, 2, 3]" :key="factor" :value="factor">{{ factor }}×</option>
        </select>
        <b>{{ price(stop.distance) }}</b>
      </label>
      <span title="当前所指 K 线收盘价减去止损距离，仅供模拟参考">收盘价 − 距离 = 参考止损价 <b>{{ price(stop.price) }}</b></span>
    </div>
    <svg v-if="active" ref="chartSvg" class="market-svg" :style="{ fontSize: fontSize + 'px' }" :viewBox="'0 0 ' + width + ' ' + viewHeight" preserveAspectRatio="xMinYMin meet"
         role="img" :aria-label="(futures ? '蜡烛图、均量线、MACD' : '蜡烛图、均量线、MACD、RSI 背离与 ATR') + '，左键拖动，Ctrl 加滚轮缩放'"
         :class="{ dragging: drag }" @pointerdown="startDrag" @pointermove="movePointer"
         @pointerup="endDrag" @pointercancel="endDrag" @lostpointercapture="endDrag"
         @pointerleave="hover = null" @wheel="zoom">
      <g v-for="(tick, index) in geometry.priceTicks" :key="index">
        <line :x1="left" :x2="right" :y1="geometry.y(tick)" :y2="geometry.y(tick)" class="grid" />
        <text :x="right + 10" :y="geometry.y(tick) + 4">{{ price(tick) }}</text>
      </g>
      <g v-for="index in geometry.dateTicks" :key="index">
        <line :x1="geometry.x(index)" :x2="geometry.x(index)" y1="24" :y2="plotBottom" class="grid" />
        <text :x="Math.max(fontSize * 1.7, geometry.x(index))" :y="plotBottom + 21" text-anchor="middle">{{ geometry.bars[index].date.slice(5) }}</text>
      </g>
      <line :x1="left" :x2="right" y1="302" y2="302" class="grid" />
      <line :x1="left" :x2="right" y1="365" y2="365" class="grid" />
      <line :x1="left" :x2="right" y1="405" y2="405" class="grid" />
      <text x="20" y="319">成交量</text>
      <g v-if="!futures">
        <line :x1="left" :x2="right" y1="445" y2="445" class="grid" />
        <text x="20" y="461">RSI 14</text>
        <text :x="20 + fontSize * 5" y="461" class="peak-label">▼ 顶背离</text>
        <text :x="20 + fontSize * 10.5" y="461" class="trough-label">▲ 底背离</text>
        <g v-for="level in [70, 30]" :key="level">
          <rect :x="left" :width="right - left" :y="level === 70 ? rsiY(100) : rsiY(30)"
                height="21" :fill="level === 70 ? up : down" opacity=".075" />
          <line :x1="left" :x2="right" :y1="rsiY(level)" :y2="rsiY(level)"
                :stroke="level === 70 ? up : down" stroke-dasharray="4 4" opacity=".72" />
          <text :x="right + 10" :y="rsiY(level) + 4">{{ level }}</text>
        </g>
        <line :x1="left" :x2="right" y1="545" y2="545" class="grid" />
        <text x="20" y="562">ATR 14</text>
        <text v-if="geometry.maxAtr" :x="right + 10" y="573">{{ price(geometry.maxAtr) }}</text>
        <text :x="right + 10" y="611">0</text>
      </g>
      <text :x="right + 10" y="409">0</text>
      <text x="20" y="382">MACD 12 · 26 · 9</text>
      <g v-for="(bar, index) in geometry.bars" :key="bar.date" :fill="bar.close >= bar.open ? up : down">
        <line :x1="geometry.x(index)" :x2="geometry.x(index)" :y1="geometry.y(bar.high)" :y2="geometry.y(bar.low)"
              :stroke="bar.close >= bar.open ? up : down" />
        <rect :x="geometry.x(index) - geometry.step * .31" :y="geometry.y(Math.max(bar.open, bar.close))"
              :width="geometry.step * .62" :height="Math.max(1, Math.abs(geometry.y(bar.close) - geometry.y(bar.open)))" />
        <rect :x="geometry.x(index) - geometry.step * .31" :y="geometry.volumeY(bar.volume)"
              :width="geometry.step * .62" :height="357 - geometry.volumeY(bar.volume)" opacity=".64" />
        <rect :x="geometry.x(index) - geometry.step * .31" :y="Math.min(405, geometry.macdY(bar.hist))"
              :width="geometry.step * .62" :height="Math.abs(405 - geometry.macdY(bar.hist))"
              :fill="bar.hist >= 0 ? up : down" opacity=".55" />
      </g>
      <path v-for="(path, index) in geometry.overlays" :key="index" :d="path" :stroke="colors[index]" fill="none" stroke-width="1.4" />
      <path v-for="(path, index) in geometry.volumes" :key="'vol' + index" :d="path" :stroke="colors[index]" fill="none" stroke-width="1.4" />
      <g v-if="!futures">
        <path :d="geometry.rsi" stroke="#c4b5fd" fill="none" stroke-width="1.6" />
        <path :d="geometry.atr" stroke="#f0b96d" fill="none" stroke-width="1.6" />
        <g v-for="signal in geometry.divergences" :key="signal.date"
           :transform="`translate(${geometry.x(signal.index)},${rsiY(signal.rsi)})`">
          <title>{{ signal.date }} 确认{{ signal.kind }} · 拐点 {{ signal.from }} → {{ signal.pivot }}</title>
          <path :d="signal.kind === '顶背离' ? 'M-5,-10 H5 L0,-1 Z' : 'M-5,10 H5 L0,1 Z'"
                :fill="signal.kind === '顶背离' ? up : down" stroke="#11231f" />
        </g>
      </g>
      <path :d="geometry.dif" :stroke="colors[0]" fill="none" stroke-width="1.3" />
      <path :d="geometry.signal" :stroke="colors[1]" fill="none" stroke-width="1.3" />
      <g v-for="m in markers" :key="m.key" :class="['trade-marker', m.buy ? 'marker-buy' : 'marker-sell']"
         :transform="`translate(${geometry.x(m.index)},0)`">
        <title>{{ m.trades.map(t => t.date + ' ' + tradeLabel(t.side) + ' ¥' + price(t.price)).join(' / ') }}</title>
        <circle v-if="m.trades.includes(focusedTrade)" class="marker-focus" cx="0"
                :cy="geometry.y(focusedTrade.price)" r="5.5" />
        <circle v-for="(trade, i) in m.trades" :key="i" cx="0" :cy="geometry.y(trade.price)" r="2.6" />
        <text text-anchor="middle" :y="m.buy ? geometry.y(geometry.bars[m.index].low) + 15 : geometry.y(geometry.bars[m.index].high) - 7">
          {{ m.buy ? 'B' : 'S' }}{{ m.trades.length > 1 ? '×' + m.trades.length : '' }}
        </text>
      </g>
      <g v-if="hover" stroke="#97a9a2" stroke-dasharray="4 4" pointer-events="none" aria-hidden="true">
        <line :x1="hover.x" :x2="hover.x" y1="24" :y2="plotBottom" />
        <line :x1="left" :x2="right" :y1="hover.y" :y2="hover.y" />
      </g>
    </svg>
  </section>
</template>
