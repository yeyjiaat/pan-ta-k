<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { emptyReason, shapeLabel, signedPercent, snapshotLabel, tailWindow } from './personal.js'

const props = defineProps({ api: { type: Object, required: true } })
const result = ref(null)
const selected = ref('')
const available = ref([])
const customMinute = ref('')
const customPicker = ref(null)
const now = ref(new Date())
const loading = ref(false)
const error = ref('')
const formatTime = value => value?.replace('T', ' ') ?? '—'
const label = computed(() => snapshotLabel(result.value?.minute, selected.value, now.value))
let pending
let timer

async function load() {
  pending?.abort()
  const controller = new AbortController()
  pending = controller
  loading.value = true
  error.value = ''
  try {
    const query = selected.value ? '?minute=' + encodeURIComponent(selected.value.slice(0, 16)) : ''
    const data = await props.api.request('/signals' + query, { signal: controller.signal })
    if (controller.signal.aborted) return
    result.value = data
    available.value = [...new Set([...(selected.value ? [selected.value] : []), ...data.available])].sort().reverse()
  } catch (failure) {
    if (!controller.signal.aborted) error.value = failure.message
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

function selectMinute(minute) {
  selected.value = minute
  if (minute && !available.value.includes(minute)) available.value = [minute, ...available.value]
  if (customPicker.value) customPicker.value.open = false
  result.value = null
  load()
}

function updateClock() {
  const previous = tailWindow(now.value)
  now.value = new Date()
  const current = tailWindow(now.value)
  if (document.hidden || selected.value || loading.value) return
  // 进入扫描时段后轮询，跨过收盘时刻再取一次末分钟快照。
  if (current.active || (previous.active && !current.active)) load()
}

function onVisibilityChange() {
  now.value = new Date()
  if (!document.hidden && !selected.value) load()
}

onMounted(() => {
  load()
  timer = window.setInterval(updateClock, 15000)
  document.addEventListener('visibilitychange', onVisibilityChange)
})
onUnmounted(() => {
  pending?.abort()
  window.clearInterval(timer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
</script>

<template>
  <div class="page-heading">
    <div><h1>尾盘提示</h1><p class="subtitle">交易日 14:50–14:59，在沪深京 A 股中匹配你的历史买点。</p></div>
    <div class="signal-actions">
      <label>查看快照<select :value="selected" @change="selectMinute($event.target.value)">
        <option value="">最近一次扫描</option>
        <option v-for="minute in available" :key="minute" :value="minute">{{ formatTime(minute) }}</option>
      </select></label>
      <button class="outline" :disabled="loading" @click="load">刷新</button>
    </div>
  </div>
  <details ref="customPicker" class="snapshot-picker">
    <summary>按日期和分钟查找历史快照</summary>
    <form class="signal-actions" @submit.prevent="selectMinute(customMinute)">
      <label>扫描分钟（北京时间）<input v-model="customMinute" type="datetime-local" required step="60"></label>
      <button class="outline">查看快照</button>
    </form>
  </details>
  <div v-if="error" class="error" role="alert">刷新失败。{{ error }}</div>
  <p v-if="loading && !result" class="loading" role="status">正在读取快照…</p>
  <template v-if="result">
    <section class="panel scan-summary" aria-label="扫描概况">
      <div class="panel-title"><h2>{{ label }}</h2><span>北京时间</span></div>
      <dl class="result-stats">
        <div><dt>扫描时刻</dt><dd class="scan-minute">{{ formatTime(result.minute) }}</dd></div>
        <div><dt>有效行情</dt><dd>{{ result.covered }} <small>/ {{ result.poolSize }} 只</small></dd></div>
        <div><dt>个人有效平仓</dt><dd>{{ result.samples }} <small>笔</small></dd></div>
        <div><dt>达标形态</dt><dd>{{ result.qualifiedGroups }} <small>种</small></dd></div>
      </dl>
      <p class="note">{{ result.status }}</p>
      <details v-if="Object.keys(result.skipped).length" class="scan-detail">
        <summary>查看跳过的标的（{{ Object.keys(result.skipped).length }}）</summary>
        <ul><li v-for="(reason, code) in result.skipped" :key="code">{{ code }} · {{ reason }}</li></ul>
      </details>
      <details v-if="result.gaps.length" class="scan-detail">
        <summary>查看漏扫时段（{{ result.gaps.length }}）</summary>
        <ul><li v-for="gap in result.gaps" :key="gap">{{ formatTime(gap) }}</li></ul>
      </details>
    </section>
    <section class="panel review" aria-label="匹配结果">
      <div class="panel-title"><h2>匹配的个人买点</h2><span>{{ result.candidates.length }} 只</span></div>
      <p class="note">每次买入后卖出计一笔。同一买点形态至少有 10 笔有效平仓，且历史盈利笔数占比严格超过 80% 才提示。</p>
      <p v-if="!result.candidates.length" class="empty snapshot-empty">{{ emptyReason(result) }}</p>
      <div v-else class="table-wrap">
        <table><thead><tr><th>标的</th><th>报价 / 行情时刻</th><th>买点形态</th><th>历史胜率</th><th>平均实际收益率</th></tr></thead>
          <tbody><tr v-for="stock in result.candidates" :key="stock.code">
            <td><strong>{{ stock.name }}</strong><small class="cell-detail">{{ stock.code }}</small></td>
            <td>¥{{ stock.price }} · {{ stock.kind }}<small class="cell-detail">{{ formatTime(stock.time) }}</small></td>
            <td>{{ shapeLabel(stock.shape) }}</td>
            <td>{{ (100 * stock.wins / stock.count).toFixed(2) }}%<small class="cell-detail">{{ stock.wins }} 笔盈利 / {{ stock.count }} 笔平仓</small></td>
            <td :class="{ positive: stock.averageReturn > 0, negative: stock.averageReturn < 0 }">{{ signedPercent(stock.averageReturn) }}</td>
          </tr></tbody>
        </table>
      </div>
    </section>
    <p class="note">胜率和平均收益取自你在扫描时已经平仓的日线训练。尾盘形态按当分钟报价估算，可能随收盘价格变化。</p>
  </template>
</template>
