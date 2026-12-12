<script setup>
import { computed } from 'vue'
import { realizedReturnPct } from './trade-return.js'
import { signedPercent } from './personal.js'

const props = defineProps({ trade: { type: Object, required: true }, previous: Object })
const pct = computed(() => realizedReturnPct(props.trade, props.previous))
const label = computed(() => {
  if (pct.value === null) return '—'
  if (pct.value === 0) return '持平 0.00%'
  const direction = pct.value > 0 ? '盈利' : '亏损'
  if (Math.abs(pct.value) < 0.005) return direction + ' <0.01%'
  return direction + ' ' + signedPercent(pct.value)
})
</script>

<template>
  <td :class="{ positive: pct > 0, negative: pct < 0 }">{{ label }}</td>
</template>
