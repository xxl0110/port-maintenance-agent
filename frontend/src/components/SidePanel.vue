<script setup>
import EvidenceTab from './EvidenceTab.vue'
import TraceTab from './TraceTab.vue'
import OrdersTab from './OrdersTab.vue'

const props = defineProps({
  activeTab: { type: String, required: true },
  citations: { type: Array, default: () => [] },
  drafts: { type: Array, default: () => [] },
  traceSteps: { type: Array, default: () => [] },
  traceId: { type: String, default: null },
  orders: { type: Array, default: () => [] },
  role: { type: String, required: true },
  submittingDraft: { type: String, default: null },
  flashCitation: { type: Object, default: null },
})
const emit = defineEmits(['update:activeTab', 'confirm', 'refresh-orders'])

const tabs = [
  { key: 'evidence', label: '证据与草稿' },
  { key: 'trace', label: '调用轨迹' },
  { key: 'orders', label: '工单记录' },
]
</script>

<template>
  <aside class="side-panel" aria-label="证据与轨迹">
    <div class="tabs" role="tablist">
      <button
        v-for="t in tabs"
        :key="t.key"
        class="tab"
        :class="{ active: activeTab === t.key }"
        role="tab"
        :aria-selected="activeTab === t.key"
        type="button"
        @click="emit('update:activeTab', t.key)"
      >
        {{ t.label }}
      </button>
    </div>

    <div class="tab-body" :class="{ active: activeTab === 'evidence' }">
      <EvidenceTab
        v-if="activeTab === 'evidence'"
        :citations="citations"
        :drafts="drafts"
        :role="role"
        :submitting-draft="submittingDraft"
        :flash-citation="flashCitation"
        @confirm="(id) => emit('confirm', id)"
      />
    </div>
    <div class="tab-body" :class="{ active: activeTab === 'trace' }">
      <TraceTab v-if="activeTab === 'trace'" :steps="traceSteps" :trace-id="traceId" />
    </div>
    <div class="tab-body" :class="{ active: activeTab === 'orders' }">
      <OrdersTab
        v-if="activeTab === 'orders'"
        :orders="orders"
        @refresh="emit('refresh-orders')"
      />
    </div>
  </aside>
</template>