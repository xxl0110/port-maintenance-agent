<script setup>
import { ref, nextTick, watch } from 'vue'
import MessageBubble from './MessageBubble.vue'

const props = defineProps({
  messages: { type: Array, required: true },
  loading: { type: Boolean, default: false },
  role: { type: String, required: true },
  roleHint: { type: String, default: '' },
  quickPrompts: { type: Array, default: () => [] },
  deviceHints: { type: Array, default: () => [] },
  modeNote: { type: String, default: '' },
})
const emit = defineEmits(['send', 'new-chat', 'update:role', 'cite', 'show-trace', 'show-draft'])

const input = ref('')
const deviceHint = ref('')
const textarea = ref(null)
const messagesEl = ref(null)

function autoResize() {
  const el = textarea.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 130) + 'px'
}

function scrollToBottom() {
  nextTick(() => {
    const box = messagesEl.value
    if (box) box.scrollTop = box.scrollHeight
  })
}

function submit(forcedText = null) {
  if (props.loading) return
  const text = (forcedText ?? input.value).trim()
  if (!text) {
    emit('empty')
    textarea.value?.focus()
    return
  }
  emit('send', { text, deviceHint: deviceHint.value })
  if (forcedText === null) {
    input.value = ''
    nextTick(autoResize)
  }
}

function onKeydown(e) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    submit()
  }
}

watch(() => props.messages.length, scrollToBottom)
watch(() => props.messages.map((m) => m.loading || m.error).join(','), scrollToBottom)

defineExpose({ focus: () => textarea.value?.focus() })
</script>

<template>
  <section class="chat-panel" aria-label="对话区">
    <div class="chat-toolbar">
      <div class="role-switch">
        <label for="role-select">当前角色</label>
        <select id="role-select" :value="role" @change="emit('update:role', $event.target.value)">
          <option value="点检员">点检员</option>
          <option value="班组长">班组长</option>
          <option value="管理员">管理员</option>
        </select>
        <span class="role-hint">{{ roleHint }}</span>
      </div>
      <button class="btn ghost" type="button" @click="emit('new-chat')">＋ 新对话</button>
    </div>

    <div ref="messagesEl" class="messages" aria-live="polite">
      <MessageBubble
        v-for="msg in messages"
        :key="msg.id"
        :msg="msg"
        @cite="(idx) => emit('cite', idx)"
        @show-trace="(steps, tid) => emit('show-trace', steps, tid)"
        @show-draft="emit('show-draft')"
      />
    </div>

    <div class="composer">
      <div class="quick-prompts" aria-label="示例问题">
        <button
          v-for="q in quickPrompts"
          :key="q"
          class="quick-chip"
          type="button"
          :disabled="loading"
          @click="submit(q)"
        >
          {{ q }}
        </button>
      </div>
      <div class="composer-row">
        <input
          v-model="deviceHint"
          class="device-input"
          list="device-list"
          placeholder="设备位号（可选）"
          maxlength="32"
          autocomplete="off"
        />
        <datalist id="device-list">
          <option v-for="d in deviceHints" :key="d.name" :value="d.name">{{ d.type_norm }} · {{ d.status_text }}</option>
        </datalist>
        <textarea
          ref="textarea"
          v-model="input"
          rows="1"
          placeholder="描述现场问题，例如：SL8 接力尾车北侧下方堵料开关缺失，只剩南侧了，要停机处理吗？"
          @input="autoResize"
          @keydown="onKeydown"
        ></textarea>
        <button class="btn primary" type="button" :disabled="loading" @click="submit()">发送</button>
      </div>
      <div class="composer-foot">
        <span>{{ modeNote }}</span>
        <span>Enter 发送 · Shift+Enter 换行</span>
      </div>
    </div>
  </section>
</template>