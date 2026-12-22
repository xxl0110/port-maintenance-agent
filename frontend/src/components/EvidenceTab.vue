<script setup>
import { computed, ref, watch, nextTick } from 'vue'
import { TYPE_LABELS, TYPE_CLASS } from '../utils/format'
import DraftCard from './DraftCard.vue'

const props = defineProps({
  citations: { type: Array, default: () => [] },
  drafts: { type: Array, default: () => [] },
  role: { type: String, required: true },
  submittingDraft: { type: String, default: null },
  flashCitation: { type: Object, default: null },
})
defineEmits(['confirm'])

const root = ref(null)
const flashIndex = ref(-1)
const orderedDrafts = computed(() => [...props.drafts].reverse())
const isEmpty = computed(() => !props.citations.length && !props.drafts.length)

watch(
  () => props.flashCitation,
  async (val) => {
    if (!val) return
    await nextTick()
    const card = root.value?.querySelector(`.citation-card[data-cite-index="${val.index}"]`)
    if (card) {
      card.scrollIntoView({ block: 'center', behavior: 'smooth' })
      flashIndex.value = val.index
      setTimeout(() => {
        if (flashIndex.value === val.index) flashIndex.value = -1
      }, 900)
    }
  }
)
</script>

<template>
  <div ref="root">
    <div v-if="isEmpty" class="empty">提交问题后，这里展示可回溯的引用出处与待确认的工单草稿。</div>

    <div v-if="citations.length">
      <h3>引用出处 <span class="count-badge">{{ citations.length }} 条</span></h3>
      <div class="citation-list">
        <div
          v-for="(c, idx) in citations"
          :key="`${c.type}-${c.id}`"
          class="citation-card"
          :class="{ flash: flashIndex === idx }"
          :data-cite-index="idx"
        >
          <div class="citation-idx">{{ idx + 1 }}</div>
          <div class="citation-main">
            <div class="citation-title">{{ c.title }}</div>
            <div v-if="c.detail" class="citation-detail">{{ c.detail }}</div>
            <div class="citation-source">来源：{{ c.source || '—' }}</div>
          </div>
          <span class="type-badge" :class="TYPE_CLASS[c.type] || ''">{{ TYPE_LABELS[c.type] || c.type || '引用' }}</span>
        </div>
      </div>
    </div>

    <div v-if="orderedDrafts.length">
      <h3>工单草稿</h3>
      <DraftCard
        v-for="d in orderedDrafts"
        :key="d.draft_id"
        :draft="d"
        :role="role"
        :submitting="submittingDraft === d.draft_id"
        @confirm="(id) => $emit('confirm', id)"
      />
    </div>
  </div>
</template>