<script setup>
import { nextTick, onMounted, onUnmounted, ref } from 'vue'
import TradeReturnCell from './TradeReturnCell.vue'
import MarketChart from './MarketChart.vue'
import StrategyHistory from './StrategyHistory.vue'
import { signedPercent } from './personal.js'

const props = defineProps({ api: { type: Object, required: true } })
const emit = defineEmits(['open'])
const rounds = ref(null)
const loading = ref(false)
const opening = ref('')
const error = ref('')
const review = ref(null)
const chart = ref(null)
const reviewHeading = ref(null)
const selectedIndex = ref(null)
let opener
let detailRequest

async function load() {
  loading.value = true
  error.value = ''
  try { rounds.value = await props.api.request('/history') }
  catch (failure) { error.value = failure.message }
  finally { loading.value = false }
}

async function openRound(id, mode, event) {
  if (opening.value) return
  opener = event.currentTarget
  opening.value = mode + id
  error.value = ''
  detailRequest = new AbortController()
  try {
    const data = await props.api.request('/sessions/' + encodeURIComponent(id), { signal: detailRequest.signal })
    if (detailRequest.signal.aborted) return
    if (mode === 'train') {
      emit('open', data)
      return
    }
    // 复盘直接使用服务端已揭示的行情切片，不切换当前训练局。
    review.value = data
    selectedIndex.value = data.trades.length ? data.trades.length - 1 : null
    await nextTick()
    if (selectedIndex.value !== null) chart.value?.focusOn(data.trades[selectedIndex.value].date)
    reviewHeading.value?.focus()
  } catch (failure) {
    if (!detailRequest.signal.aborted) error.value = failure.message
  } finally {
    opening.value = ''
  }
}

function locate(index) {
  selectedIndex.value = index
  chart.value?.focusOn(review.value.trades[index].date)
  reviewHeading.value?.scrollIntoView({ block: 'start' })
}

async function backToList() {
  review.value = null
  selectedIndex.value = null
  await nextTick()
  opener?.focus()
}

onMounted(load)
onUnmounted(() => detailRequest?.abort())
</script>

<template>
  <div class="page-heading">
    <div><h1>训练历史</h1><p class="subtitle">继续未完成的盲盘，或回看已结算的成交与收益。</p></div>
    <button v-if="!review" class="outline" :disabled="loading || !!opening" @click="load">刷新记录</button>
  </div>
  <div v-if="error" class="error" role="alert">{{ error }}</div>
  <section v-show="!review" class="panel review" aria-label="训练记录" :aria-busy="loading">
    <div class="panel-title"><h2>我的训练</h2><span v-if="rounds">{{ rounds.length }} 局</span></div>
    <p v-if="loading && !rounds" class="empty" role="status">正在加载训练记录…</p>
    <p v-else-if="rounds?.length === 0" class="empty">还没有训练记录。开始一局盲盘后，可在这里续练。</p>
    <div v-if="rounds?.length" class="table-wrap">
      <table>
        <thead><tr><th>训练局</th><th>状态</th><th>回放进度</th><th>收益率</th><th>成交</th><th>操作</th></tr></thead>
        <tbody><tr v-for="item in rounds" :key="item.id">
          <td><strong>{{ item.done ? item.symbol : '未揭晓标的' }}</strong><small class="cell-detail">局号 {{ item.id.slice(0, 8) }}</small></td>
          <td>{{ item.done ? '已结算' : '进行中' }}</td><td>{{ item.shown }} / {{ item.total }}</td>
          <td :class="{ positive: item.returnPct > 0, negative: item.returnPct < 0 }">{{ signedPercent(item.returnPct) }}</td>
          <td>{{ item.trades }} 笔</td>
          <td><div class="history-actions">
            <button class="outline" :disabled="!!opening" @click="openRound(item.id, 'review', $event)">{{ opening === 'review' + item.id ? '打开中…' : '查看买卖点' }}</button>
            <button class="outline" :disabled="!!opening" @click="openRound(item.id, 'train', $event)">{{ opening === 'train' + item.id ? '打开中…' : item.done ? '查看结算' : '继续训练' }}</button>
          </div></td>
        </tr></tbody>
      </table>
    </div>
  </section>
  <section v-if="review" class="panel review" aria-label="个人买卖点复盘">
    <div class="panel-title">
      <h2 ref="reviewHeading" tabindex="-1">我的买卖点 · {{ review.symbol || '未揭晓标的' }}</h2>
      <button class="outline" @click="backToList">返回我的训练</button>
    </div>
    <p class="note">局号 {{ review.id.slice(0, 8) }} · {{ review.done ? '已结算' : '进行中' }} · 回放 {{ review.shown }} / {{ review.total }}</p>
    <MarketChart ref="chart" :candles="review.candles" :trades="review.trades" :focused-trade="review.trades[selectedIndex]" />
    <h3>本局成交 · {{ review.trades.length }} 笔</h3>
    <p v-if="!review.trades.length" class="empty">本局还没有买卖记录。</p>
    <div v-else class="table-wrap"><table>
      <thead><tr><th>成交日期</th><th>方向</th><th>成交价</th><th>本笔盈亏</th><th>股数</th><th>图上定位</th></tr></thead>
      <tbody><tr v-for="(trade, i) in review.trades" :key="i" :class="{ 'selected-fill': selectedIndex === i }">
        <td>{{ trade.date }}</td><td><b :class="trade.side === 'BUY' ? 'positive' : 'negative'">{{ trade.side === 'BUY' ? 'B 买入' : 'S 卖出' }}</b></td>
        <td>¥{{ trade.price }}</td><TradeReturnCell :trade="trade" :previous="review.trades[i - 1]" /><td>{{ trade.shares }}</td>
        <td><button class="outline" :aria-pressed="selectedIndex === i" @click="locate(i)">定位</button></td>
      </tr></tbody>
    </table></div>
  </section>
  <p class="note">记录关联当前浏览器。清除网站数据后，将失去这些记录的访问凭证。</p>
  <StrategyHistory v-show="!review" :api="api" />
</template>
