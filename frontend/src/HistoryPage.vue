<script setup>
import { onMounted, ref } from 'vue'
import StrategyHistory from './StrategyHistory.vue'
import { signedPercent } from './personal.js'

const props = defineProps({ api: { type: Object, required: true } })
const emit = defineEmits(['open'])
const rounds = ref(null)
const loading = ref(false)
const opening = ref('')
const error = ref('')

async function load() {
  loading.value = true
  error.value = ''
  try { rounds.value = await props.api.request('/history') }
  catch (failure) { error.value = failure.message }
  finally { loading.value = false }
}

async function openRound(id) {
  opening.value = id
  error.value = ''
  try { emit('open', await props.api.request('/sessions/' + encodeURIComponent(id))) }
  catch (failure) { error.value = failure.message }
  finally { opening.value = '' }
}

onMounted(load)
</script>

<template>
  <div class="page-heading">
    <div><h1>训练历史</h1><p class="subtitle">继续未完成的盲盘，或回看已结算的成交与收益。</p></div>
    <button class="outline" :disabled="loading || !!opening" @click="load">刷新记录</button>
  </div>
  <div v-if="error" class="error" role="alert">{{ error }}</div>
  <StrategyHistory :api="api" />
  <section class="panel review" aria-label="训练记录" :aria-busy="loading">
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
          <td><button class="outline" :disabled="!!opening" @click="openRound(item.id)">{{ opening === item.id ? '打开中…' : item.done ? '查看结算' : '继续训练' }}</button></td>
        </tr></tbody>
      </table>
    </div>
  </section>
  <p class="note">记录关联当前浏览器。清除网站数据后，将失去这些记录的访问凭证。</p>
</template>
