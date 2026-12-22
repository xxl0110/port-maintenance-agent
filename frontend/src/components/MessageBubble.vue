<script setup>
import { computed } from 'vue'
import { INTENT_LABELS, MODE_LABELS, TYPE_LABELS, renderAnswer } from '../utils/format'

const props = defineProps({
  msg: { type: Object, required: true },
})
defineEmits(['cite', 'show-trace', 'show-draft'])

const data = computed(() => props.msg.data || null)
const modeLabel = computed(() => MODE_LABELS[data.value?.mode] || data.value?.mode || '')
const intentLabel = computed(() => INTENT_LABELS[data.value?.intent] || data.value?.intent || '回答')
const citationLabel = (c) => `${TYPE_LABELS[c.type] || c.type} · ${c.id}`
</script>

<template>
  <div v-if="msg.role === 'user'" class="msg user">
    <div class="bubble">{{ msg.text }}</div>
  </div>

  <div v-else class="msg assistant">
    <div class="msg-avatar">智</div>
    <div class="bubble">
      <div class="assistant-meta">
        <span class="meta-tag" :class="msg.error ? 'danger' : 'teal'">{{ msg.error ? '请求失败' : '智能体' }}</span>
        <template v-if="data && !msg.error">
          <span class="meta-sep">·</span>
          <span class="meta-tag teal">{{ intentLabel }}</span>
          <span class="meta-sep">·</span>
          <span class="meta-tag" :class="data.mode === 'llm' ? 'teal' : 'gray'">{{ modeLabel }}</span>
        </template>
        <span class="meta-sep">·</span>
        <span class="meta-time">{{ msg.time }}</span>
        <template v-if="data && !msg.error && !msg.loading">
          <span class="meta-sep">·</span>
          <span class="meta-elapsed">{{ data.elapsed_ms ?? 0 }} ms</span>
        </template>
      </div>

      <div v-if="msg.loading" class="typing" aria-label="正在分析"><i></i><i></i><i></i></div>

      <template v-else-if="msg.error">
        <div class="answer"><div class="ans-line">{{ msg.error }}</div></div>
        <div class="degrade-note">请确认后端服务（Java 8080 / Python 8000）、MySQL 与 Redis 是否正常运行，然后重试。</div>
      </template>

      <template v-else-if="data">
        <div v-html="renderAnswer(data.answer)"></div>
        <div v-if="data.degradation_reason" class="degrade-note">已自动降级：{{ data.degradation_reason }}</div>
        <div v-if="data.validation && data.validation.passed === false" class="degrade-note">
          校验提示：{{ (data.validation.issues || []).join('；') }}
        </div>
        <div v-if="(data.citations || []).length || (data.steps || []).length || data.draft" class="msg-foot">
          <button
            v-for="(c, idx) in data.citations || []"
            :key="`${c.type}-${c.id}`"
            type="button"
            class="cite-chip"
            :title="c.title"
            @click="$emit('cite', idx)"
          >
            <b>[{{ idx + 1 }}]</b>{{ citationLabel(c) }}
          </button>
          <button
            v-if="(data.steps || []).length"
            type="button"
            class="link-btn"
            @click="$emit('show-trace', data.steps, data.trace_id)"
          >
            查看调用轨迹（{{ data.steps.length }} 步）
          </button>
          <button v-if="data.draft" type="button" class="link-btn" @click="$emit('show-draft')">查看工单草稿</button>
        </div>
      </template>
    </div>
  </div>
</template>