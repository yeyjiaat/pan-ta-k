<script setup>
import { computed, nextTick, onMounted, onUnmounted, reactive, ref } from 'vue'
import { isBuy, tradeLabel } from './trade-markers.js'
import TradeReturnCell from './TradeReturnCell.vue'
import MarketChart from './MarketChart.vue'
import HistoryPage from './HistoryPage.vue'
import SignalsPage from './SignalsPage.vue'
const props = defineProps({
  api: { type: Object, required: true },
  storage: Object,
})
const { request } = props.api
const pages = { training: '盘感训练', futures: '期货模拟', history: '训练历史', signals: '尾盘提示' }
function currentPage() {
  const name = window.location.hash.slice(1)
  return Object.hasOwn(pages, name) ? name : 'training'
}
const page = ref(currentPage())
// 请求与存储都归属发起它的页面。切换页面时，迟到的响应不会覆盖另一种训练。
const sessions = reactive({
  training: { key: 'pantak-round', endpoint: '/sessions', round: null, busy: false, error: '' },
  futures: { key: 'pantak-futures-round', endpoint: '/futures', round: null, busy: false, error: '' },
})
const session = computed(() => sessions[page.value])
const futures = computed(() => page.value === 'futures')
const round = computed(() => session.value?.round)
const busy = computed(() => session.value?.busy)
const error = computed(() => session.value?.error)
const showImport = ref(false)
const review = ref(null)
const settlement = ref(null)
const currentCandle = computed(() => round.value?.candles.at(-1))
const symbol = ref('')
const file = ref(null)
const currency = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2, minimumFractionDigits: 2 })
const money = value => currency.format(value)
const price = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 4 })
const percentage = computed(() => {
  const value = round.value?.returnPct ?? 0
  return (value >= 0 ? '+' : '') + value.toFixed(2) + '%'
})
const equityPath = computed(() => {
  const points = round.value?.curve ?? []
  if (points.length <= 1) return 'M 0 26 L 240 26'
  const values = points.map(point => point.equity)
  const low = Math.min(...values)
  const high = Math.max(...values)
  return values.map((value, index) => {
    const x = index * 240 / (values.length - 1)
    const y = high === low ? 26 : 46 - 40 * (value - low) / (high - low)
    return `${index === 0 ? 'M' : 'L'} ${x} ${y}`
  }).join(' ')
})

async function run(work) {
  const owner = session.value
  if (!owner || owner.busy) return
  owner.busy = true
  owner.error = ''
  const apply = value => {
    const reveal = value.done && (!owner.round?.done || owner.round.id !== value.id)
    owner.round = value
    if (reveal) nextTick(() => {
      if (session.value === owner) settlement.value?.showModal()
    })
    try { props.storage?.setItem(owner.key, value.id) } catch { /* 仍可在当前页面训练 */ }
  }
  try {
    await work(apply, owner)
  } catch (failure) {
    owner.error = failure.message
  } finally {
    owner.busy = false
  }
}

function start() {
  return run(async (apply, owner) => {
    let saved
    try { saved = props.storage?.getItem(owner.key) } catch { /* 浏览器禁用存储 */ }
    if (saved) {
      try {
        const data = await request('/sessions/' + saved)
        if (Boolean(data.futures) === (owner === sessions.futures)) return apply(data)
      } catch (failure) {
        if (failure.status !== 404 && failure.status !== 400) throw failure
      }
    }
    apply(await request(owner.endpoint, { method: 'POST' }))
  })
}

function act(action) {
  return run(async apply => {
    const path = '/sessions/' + round.value.id
    try {
      apply(await request(`${path}/${action}?version=${round.value.version}`, { method: 'POST' }))
    } catch (failure) {
      if (failure.status === 409) apply(await request(path))
      throw failure
    }
  })
}

function upload() {
  return run(async apply => {
    if (!file.value) throw new Error('请选择 CSV 文件')
    const body = new FormData()
    body.append('symbol', symbol.value)
    body.append('file', file.value)
    apply(await request('/import', { method: 'POST', body }))
    showImport.value = false
    file.value = null
    symbol.value = ''
  })
}

function shortcut(event) {
  if (!round.value || round.value.done || busy.value || showImport.value || event.repeat
      || event.isComposing || event.ctrlKey || event.metaKey || event.altKey
      || event.target.closest('input, textarea, select, [contenteditable]')) return
  const key = event.key.toLowerCase()
  if (key === 'n') act('next')
  if (futures.value) {
    if (key === 'b' && !round.value.shares) act('long')
    if (key === 's' && !round.value.shares) act('short')
    if (key === 'c' && round.value.shares) act('close')
    return
  }
  if (key === 'b' && round.value.shares === 0) act('buy')
  if (key === 's' && round.value.shares > 0) act('sell')
}

function visit(name) {
  showImport.value = false
  window.location.hash = name
  syncPage()
}

function syncPage() {
  page.value = currentPage()
  showImport.value = false
  if (session.value && !round.value && !busy.value) start()
}

onMounted(() => {
  syncPage()
  window.addEventListener('hashchange', syncPage)
  window.addEventListener('keydown', shortcut)
})
onUnmounted(() => {
  window.removeEventListener('keydown', shortcut)
  window.removeEventListener('hashchange', syncPage)
})
</script>

<template>
  <div class="shell">
    <header class="site-header">
      <div class="brand"><span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i></span><span>盘它K</span></div>
      <nav class="page-nav" aria-label="主导航">
        <button v-for="(name, key) in pages" :key="key" :aria-current="page === key ? 'page' : undefined"
                @click="visit(key)">{{ name }}</button>
      </nav>
      <button v-if="page === 'training'" class="outline import-trigger" @click="showImport = !showImport" :aria-expanded="showImport">导入行情</button>
    </header>

    <main>
      <p v-if="!api.persistent" class="error" role="status">浏览器已禁用本地存储。刷新或关闭页面后，将失去本次训练的访问凭证。</p>
      <HistoryPage v-if="page === 'history'" :api="api" />
      <SignalsPage v-else-if="page === 'signals'" :api="api" />
      <template v-else>
      <form v-if="showImport" class="import-panel" @submit.prevent="upload">
        <label>标的名称<input v-model="symbol" maxlength="50" placeholder="例如：样本 A" required></label>
        <label>日 K CSV<input type="file" accept=".csv,text/csv" required @change="file = $event.target.files[0]"></label>
        <button class="primary" :disabled="busy">导入并开始</button>
        <button type="button" class="outline" @click="showImport = false">取消</button>
        <p>按日期升序排列，支持 301–500 根日 K。表头为 date,open,high,low,close,volume。</p>
      </form>

      <div v-if="error" class="error" role="alert">{{ error }}</div>
      <div v-if="!round" class="loading">
        <p v-if="busy">正在准备训练行情…</p>
        <button v-else class="primary" @click="start">重试加载</button>
      </div>

      <template v-else>
        <div class="page-heading">
          <div>
            <p class="eyebrow">{{ futures ? '商品期货 · 主力连续日线' : round.historical ? 'A 股历史行情' : round.demo ? '演示行情' : '导入行情' }}</p>
            <h1>{{ round.done ? '本局已完成' : futures ? '期货盲盘' : '逐根盲盘' }}</h1>
            <p class="subtitle">{{ round.done ? round.symbol : futures ? '逐根揭示行情，选择做多或做空。结算后揭晓品种。' : '根据已揭示的行情判断，再决定是否交易。' }}</p>
          </div>
          <div class="round-actions">
            <button v-if="round.result" class="outline" @click="settlement.showModal()">查看结算</button>
            <button class="outline" :disabled="busy" @click="act('reset')">重练本局</button>
            <button class="outline" :disabled="busy" @click="act('switch')">换一局</button>
          </div>
        </div>

        <div class="workspace">
          <MarketChart :key="page" :futures="futures" :candles="round.candles" :trades="round.trades" />

          <aside class="controls" aria-label="训练控制">
            <section class="panel progress-panel">
              <div class="panel-title"><h2>回放进度</h2><strong>{{ round.shown }} / {{ round.total }}</strong></div>
              <progress :value="round.shown" :max="round.total" aria-label="已揭示 K 线"></progress>
              <button class="primary next" :disabled="busy || round.done" @click="act('next')">
                {{ round.done ? '回放结束' : '揭示下一根' }} <kbd v-if="!round.done">N</kbd>
              </button>
            </section>

            <section v-if="futures" class="panel trade-panel">
              <div class="panel-title">
                <h2>期货模拟</h2>
                <span>{{ round.shares > 0 ? '多仓 · 1 手' : round.shares < 0 ? '空头 · 1 手' : '空仓' }}</span>
              </div>
              <dl class="positions">
                <div><dt>可用资金</dt><dd>¥{{ money(round.equity - round.margin) }}</dd></div>
                <div><dt>占用保证金</dt><dd>¥{{ money(round.margin) }}</dd></div>
                <div v-if="round.shares"><dt>开仓价</dt><dd>{{ price.format(round.entryPrice) }}</dd></div>
                <div v-if="round.shares"><dt>浮动盈亏</dt>
                  <dd :class="{ positive: round.equity > round.cash, negative: round.equity < round.cash }">¥{{ money(round.equity - round.cash) }}</dd>
                </div>
              </dl>
              <div class="trade-actions">
                <button class="buy" :disabled="busy || round.done || !!round.shares" @click="act('long')">开多 <kbd>B</kbd></button>
                <button class="sell" :disabled="busy || round.done || !!round.shares" @click="act('short')">开空 <kbd>S</kbd></button>
                <button class="primary close-position" :disabled="busy || round.done || !round.shares" @click="act('close')">平仓 <kbd>C</kbd></button>
              </div>
              <p class="note">收盘价 {{ price.format(currentCandle.close) }} · {{ currentCandle.date }}</p>
              <p class="note">每次 1 手 · 每点 10 元 · 保证金 10%</p>
              <details class="note">
                <summary>模拟交易规则</summary>
                <p>按当前收盘价成交，保证金不足或回放结束时自动平仓。单笔盈亏百分比按开仓合约价值计算。主连换月可能跳价，未计手续费、滑点和移仓成本。</p>
              </details>
            </section>

            <section v-else class="panel trade-panel">
              <div class="panel-title"><h2>模拟交易</h2><span>{{ round.shares ? '持仓中' : '空仓' }}</span></div>
              <dl class="positions">
                <div><dt>可用资金</dt><dd>¥{{ money(round.cash) }}</dd></div>
                <div><dt>持仓股数</dt><dd>{{ round.shares.toLocaleString('zh-CN') }} 股</dd></div>
                <div v-if="round.shares"><dt>持仓成本</dt><dd>¥{{ price.format(round.entryPrice) }} / 股</dd></div>
              </dl>
              <div class="trade-actions">
                <button class="buy" :disabled="busy || round.done || round.shares > 0" @click="act('buy')">买入 <kbd>B</kbd></button>
                <button class="sell" :disabled="busy || round.done || round.shares === 0" @click="act('sell')">卖出 <kbd>S</kbd></button>
              </div>
              <p class="note" v-if="!round.done">成交价 ¥{{ price.format(currentCandle.close) }} · {{ currentCandle.date }}</p>
              <p class="note">全仓模拟 · 零手续费</p>
            </section>

            <section class="panel performance">
              <div class="panel-title"><h2>本局收益</h2><span>{{ round.done ? '已结算' : '按收盘价估值' }}</span></div>
              <strong class="return" :class="{ negative: round.returnPct < 0, positive: round.returnPct > 0 }">{{ percentage }}</strong>
              <svg viewBox="0 0 240 52" preserveAspectRatio="none" role="img" aria-label="本局权益曲线">
                <path d="M 0 49 H 240" stroke="#d9e5df" fill="none" />
                <path :d="equityPath" stroke="#287763" stroke-width="2" fill="none" vector-effect="non-scaling-stroke" />
              </svg>
              <div class="equity"><span>账户权益</span><strong>¥{{ money(round.equity) }}</strong></div>
              <button class="outline review-link" @click="review?.scrollIntoView({behavior: 'smooth'})">查看成交记录</button>
            </section>
          </aside>
        </div>

        <dialog v-if="round.result" ref="settlement" class="panel result settlement" aria-labelledby="settlement-title">
          <div class="panel-title"><h2 id="settlement-title">本局结算</h2><button class="outline" autofocus @click="settlement.close()">关闭</button></div>
          <h3>{{ round.symbol }}</h3>
          <p>截取区间 {{ round.candles[0].date }} 至 {{ round.candles.at(-1).date }}</p>
          <dl class="result-stats">
            <div><dt>本局评分</dt><dd>{{ round.result.score }} <small>/ 100</small></dd></div>
            <div><dt>收益率</dt><dd>{{ percentage }}</dd></div>
            <div><dt>盈亏比</dt><dd>{{ round.result.profitLossRatio?.toFixed(2) ?? '—' }}</dd></div>
            <div><dt>胜率</dt><dd>{{ round.result.winRatePct == null ? '—' : round.result.winRatePct.toFixed(2) + '%' }}</dd></div>
            <div><dt>{{ futures ? '开仓' : '买入' }}次数</dt><dd>{{ round.result.buyCount }}</dd></div>
            <div><dt>{{ futures ? '平仓' : '卖出' }}次数</dt><dd>{{ round.result.sellCount }}</dd></div>
          </dl>
          <details class="note">
            <summary>评分与统计规则</summary>
            <p>评分为 60 分加上收益率百分点的两倍，满分 100 分，最低 0 分。全局未交易记 0 分。</p>
            <p>胜率为盈利平仓数除以平仓总数。盈亏比为平均盈利除以平均亏损的绝对值，需要同时有盈利和亏损的平仓。计算条件不足时显示「—」。</p>
          </details>
        </dialog>

        <section ref="review" class="panel review">
          <div class="panel-title"><h2>本局成交</h2><span>{{ round.trades.length }} 笔</span></div>
          <p v-if="!round.trades.length" class="empty">本局还没有模拟成交。</p>
          <div v-else class="table-wrap">
            <table>
              <thead><tr><th>日期</th><th>方向</th><th>成交价</th><th>本笔盈亏</th><th>{{ futures ? '手数' : '股数' }}</th><th>{{ futures ? '合约价值' : '成交金额' }}</th></tr></thead>
              <tbody><tr v-for="(trade, index) in round.trades" :key="index">
                <td>{{ trade.date }}</td><td :class="isBuy(trade.side) ? 'positive' : 'negative'">{{ tradeLabel(trade.side) }}</td>
                <td>¥{{ price.format(trade.price) }}</td><TradeReturnCell :trade="trade" :previous="round.trades[index - 1]" /><td>{{ trade.shares }}</td><td>¥{{ money(trade.amount) }}</td>
              </tr></tbody>
            </table>
          </div>
        </section>
      </template>
      </template>
    </main>
  </div>
</template>
