<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { sortStrategyRuns } from './strategy-sort.js'
import MarketChart from './MarketChart.vue'
import { signedPercent } from './personal.js'

const props = defineProps({ api: { type: Object, required: true } })
const runs = ref([])
const sort = ref(null)
const columns = [{ field: 'winRate', label: '逐笔胜率' }, { field: 'returnPct', label: '组合收益率' }]
const directions = [
  { key: 'ascending', label: '从低到高', icon: '▲' },
  { key: 'descending', label: '从高到低', icon: '▼' }
]
const sortedRuns = computed(() => sort.value
  ? sortStrategyRuns(runs.value, sort.value.field, sort.value.direction)
  : runs.value)
const selected = ref(null)
const code = ref('')
const stock = ref(null)
const error = ref('')
const loading = ref(false)
const chart = ref(null)
const chartSection = ref(null)
const selectedFill = ref(null)
const selectedStock = computed(() => selected.value?.stocks.find(s => s.code === code.value))
const rate = r => r.closed ? (r.wins * 100 / r.closed).toFixed(2) + '%' : '—'
const curve = computed(() => {
  const values = selected.value?.equityCurve?.map(point => point[1])
  if (!values?.length) return null
  const upper = Math.max(0, ...values)
  const lower = Math.min(0, ...values)
  const y = value => 4 + 92 * (upper - value) / (upper - lower || 1)
  return {
    upper, lower, zero: y(0),
    points: values.map((v, i) => [600 * i / Math.max(1, values.length - 1), y(v)].join(',')).join(' ')
  }
})
let pending

async function load(path, accept) {
  pending?.abort()
  const request = new AbortController()
  pending = request
  loading.value = true
  error.value = ''
  try {
    const data = await props.api.request(path, { signal: request.signal })
    if (!request.signal.aborted) await accept(data)
  } catch (failure) {
    if (!request.signal.aborted) error.value = failure.message
  } finally {
    if (!request.signal.aborted) loading.value = false
  }
}

function list() {
  selected.value = null
  stock.value = null
  return load('/strategy-history', data => { runs.value = data })
}

function openRun(run) {
  selected.value = run
  code.value = (run.stocks.find(s => s.buys > 0) ?? run.stocks[0]).code
  return openStock()
}

function openStock() {
  stock.value = null
  selectedFill.value = null
  return load('/strategy-history/' + selected.value.id + '/' + code.value, async data => {
    stock.value = data
    await nextTick()
    if (data.trades.length) locate(data.trades.length - 1, false)
  })
}

function locate(index, scroll = true) {
  selectedFill.value = index
  chart.value?.focusOn(stock.value.trades[index].date)
  if (scroll) chartSection.value?.scrollIntoView({ block: 'start' })
}

onMounted(list)
onUnmounted(() => pending?.abort())
</script>

<template>
  <section class="panel strategy-history" aria-label="策略模拟">
    <div class="panel-title">
      <h2>{{ selected ? selected.strategy + ' · ' + selected.name : '策略模拟' }}</h2>
      <button class="outline" @click="list">{{ selected ? '返回策略列表' : '刷新模拟' }}</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }} <button v-if="selected" class="outline" @click="openStock">重试</button></p>
    <p v-if="loading" class="note" role="status">正在读取策略记录…</p>
    <template v-if="!selected">
      <p v-if="!runs.length && !loading && !error" class="empty">尚无本地策略记录。运行回测后，模拟成交会自动出现在这里。</p>
      <div v-if="runs.length" class="table-wrap"><table>
        <thead><tr><th>策略 / 区间</th><th>盈利 / 平仓</th>
          <th v-for="col in columns" :key="col.field" scope="col"
              :aria-sort="sort?.field === col.field ? sort.direction : undefined">
            <span class="strategy-sort-label">{{ col.label }}
              <span class="strategy-sort-buttons">
                <button v-for="d in directions" :key="d.key" type="button"
                        :title="col.label + '：' + d.label" :aria-label="col.label + '：' + d.label"
                        :aria-pressed="sort?.field === col.field && sort.direction === d.key"
                        @click="sort = { field: col.field, direction: d.key }">{{ d.icon }}</button>
              </span>
            </span>
          </th><th>操作</th></tr></thead>
        <tbody><tr v-for="r in sortedRuns" :key="r.id">
          <td><strong>{{ r.strategy }} · {{ r.name }}</strong><small class="cell-detail">{{ r.start }} 至 {{ r.end }}</small></td>
          <td>{{ r.wins }} / {{ r.closed }}</td><td>{{ rate(r) }}</td><td>{{ Number.isFinite(r.returnPct) ? signedPercent(r.returnPct) : '—' }}</td>
          <td><button class="outline" @click="openRun(r)">查看买卖点</button></td>
        </tr></tbody>
      </table></div>
    </template>
    <template v-else>
      <p class="note">{{ selected.start }} 至 {{ selected.end }} · {{ selected.stocks.length }} 只股票 · {{ selected.entryLabel ?? (selected.discountPct ? "限价低于前收 " + selected.discountPct + "%" : "次日开盘买入") }} · {{ selected.targetPct == null ? (selected.exitLabel ?? "放量反弹信号卖出") : "止盈 " + selected.targetPct + "%" }} · {{ selected.stopPct == null ? "无固定价格止损" : "止损 " + selected.stopPct + "%" }} · 单边成本 {{ selected.costPct }}%</p>
      <dl class="result-stats">
        <div><dt>盈利 / 平仓</dt><dd>{{ selected.wins }} / {{ selected.closed }}</dd></div>
        <div><dt>逐笔胜率</dt><dd>{{ rate(selected) }}</dd></div>
        <div><dt>组合收益率</dt><dd>{{ Number.isFinite(selected.returnPct) ? signedPercent(selected.returnPct) : '—' }}</dd></div>
        <div><dt>平均每笔净收益</dt><dd>{{ selected.meanPct == null ? "—" : selected.meanPct.toFixed(3) + "%" }}</dd></div>
        <div v-if="'payoffRatio' in selected"><dt>逐笔盈亏比</dt><dd>{{ selected.payoffRatio == null ? '—' : selected.payoffRatio.toFixed(2) + ' 倍' }}</dd></div>
        <div><dt>最大回撤</dt><dd>{{ selected.drawdownPct.toFixed(2) }}%</dd></div>
        <div><dt>期末持仓</dt><dd>{{ selected.openPositions }} 只</dd></div>
      </dl>
      <figure v-if="curve" class="equity-plot">
        <figcaption>组合累计净收益 · {{ selected.start }} 至 {{ selected.end }}</figcaption>
        <small>{{ signedPercent(curve.upper) }}</small>
        <svg viewBox="0 0 600 100" preserveAspectRatio="none" width="100%" height="130" role="img" aria-label="每日收盘组合累计净收益曲线">
          <line x1="0" x2="600" :y1="curve.zero" :y2="curve.zero" stroke="currentColor" opacity=".35" stroke-dasharray="4 4" />
          <polyline :points="curve.points" fill="none" stroke="#539afb" stroke-width="2" vector-effect="non-scaling-stroke" />
        </svg>
        <small>{{ signedPercent(curve.lower) }} · 最长连续低于前高 {{ selected.underwaterDays }} 个交易日</small>
      </figure>
      <div ref="chartSection" class="stock-picker">
        <label>股票 <select v-model="code" @change="openStock"><option v-for="s in selected.stocks" :value="s.code" :key="s.code">
          {{ s.name }}（{{ s.code }}）
        </option></select></label>
        <span><b class="positive">B 买入</b> {{ selectedStock.buys }} 次 · <b class="negative">S 卖出</b> {{ selectedStock.sells }} 次</span>
      </div>
      <template v-if="stock">
        <MarketChart ref="chart" :key="code" :candles="stock.candles" :trades="stock.trades" :focused-trade="stock.trades[selectedFill]" />
        <h3>{{ selectedStock.name }}成交明细</h3>
        <p v-if="!stock.trades.length" class="empty">本股票在这个区间没有模拟成交。</p>
        <div v-else class="table-wrap"><table>
          <thead><tr><th>成交日期</th><th>方向</th><th>成交价</th><th>股数</th><th>卖出原因</th><th>本笔扣费收益率</th><th>图上定位</th></tr></thead>
          <tbody><tr v-for="(t, i) in stock.trades" :key="i" :class="{ 'selected-fill': selectedFill === i }">
            <td>{{ t.date }}</td><td><b :class="t.side === 'BUY' ? 'positive' : 'negative'">{{ t.side === 'BUY' ? 'B 买入' : 'S 卖出' }}</b></td>
            <td>¥{{ t.price }}</td><td>{{ t.shares }}</td><td>{{ t.reason ?? '—' }}</td>
            <td>{{ t.returnPct == null ? '—' : signedPercent(t.returnPct) }}</td>
            <td><button class="outline" @click="locate(i)">定位</button></td>
          </tr></tbody>
        </table></div>
      </template>
    </template>
  </section>
</template>
