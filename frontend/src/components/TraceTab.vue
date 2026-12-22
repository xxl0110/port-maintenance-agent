<script setup>
import { computed } from 'vue'

const props = defineProps({
  steps: { type: Array, default: () => [] },
  traceId: { type: String, default: null },
})
const emptyText = computed(() => {
  if (props.traceId) return '本次回答未触发工具调用（如澄清类问题），仅完成了意图识别与会话记忆。'
  return '每次回答的工具调用轨迹会显示在这里，可展开参数与返回摘要。'
})
const prettyArgs = (args) => JSON.stringify(args ?? {}, null, 2)
</script>

<template>
  <div v-if="!steps.length" class="empty">{{ emptyText }}</div>
  <div v-else class="trace-list">
    <div v-for="s in steps" :key="s.step" class="trace-step" :class="{ fail: s.ok === false }">
      <div class="trace-no">{{ s.step }}</div>
      <div class="trace-head">
        <span class="trace-tool">{{ s.tool }}</span>
        <span class="trace-badge" :class="s.ok === false ? 'fail' : 'ok'">{{ s.ok === false ? '失败' : '成功' }}</span>
        <span class="trace-ms">{{ Number(s.elapsed_ms || 0).toFixed(1) }} ms</span>
      </div>
      <div class="trace-summary">{{ s.summary }}</div>
      <details>
        <summary>查看调用参数</summary>
        <pre class="trace-args">{{ prettyArgs(s.args) }}</pre>
      </details>
    </div>
  </div>
</template>