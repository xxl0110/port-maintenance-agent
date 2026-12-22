<script setup>
import { computed } from 'vue'

const props = defineProps({
  draft: { type: Object, required: true },
  role: { type: String, required: true },
  submitting: { type: Boolean, default: false },
})
defineEmits(['confirm'])

const confirmed = computed(() => props.draft.status === 'CONFIRMED')
const candidates = computed(() =>
  (props.draft.owner_candidates || [])
    .map((c) => `${c.name}${c.related_count != null ? `（相关 ${c.related_count} 条）` : ''}`)
    .join('、')
)
const owner = computed(() => {
  if (!props.draft.suggested_owner) return '待定'
  return `${props.draft.suggested_owner}${props.draft.owner_no ? `（工号 ${props.draft.owner_no}）` : ''}`
})
</script>

<template>
  <div class="draft-card" :class="{ confirmed }" :data-draft-id="draft.draft_id">
    <div class="draft-head">
      <span class="draft-title">{{ draft.device_name || '工单' }} · {{ draft.part_name || '部位待确认' }}</span>
      <span class="draft-state">{{ confirmed ? '已确认' : '草稿 · 待确认' }}</span>
    </div>
    <dl class="draft-grid">
      <dt>草稿编号</dt>
      <dd class="mono">{{ draft.draft_id || '—' }}</dd>
      <dt>设备</dt>
      <dd>{{ draft.device_name || '—' }}{{ draft.device_code ? `（${draft.device_code}）` : '' }} · {{ draft.device_type || '' }}</dd>
      <dt>设备状态</dt>
      <dd>{{ draft.device_status || '—' }}</dd>
      <dt>检修部位</dt>
      <dd>{{ draft.part_name || '—' }}</dd>
      <dt>检修项目</dt>
      <dd>{{ draft.project_name || '—' }}</dd>
      <dt>检修内容</dt>
      <dd>{{ draft.content || '—' }}</dd>
      <dt>检修等级</dt>
      <dd>起修 {{ draft.repair_level || '—' }} 级 / 维修 {{ draft.maintenance_level || '—' }} 级</dd>
      <dt>建议负责人</dt>
      <dd>{{ owner }}</dd>
      <dt>发起人</dt>
      <dd>{{ draft.created_by || '—' }}{{ draft.created_at ? ` · ${draft.created_at}` : '' }}</dd>
    </dl>
    <div v-if="candidates" class="draft-owner-candidates">候选负责人：{{ candidates }}</div>
    <div v-if="confirmed && draft.order_no" class="draft-order-no">
      已落库工单号：{{ draft.order_no }}{{ draft.confirmed_by ? ` · 确认人 ${draft.confirmed_by}` : '' }}
    </div>
    <div v-if="!confirmed" class="draft-actions">
      <button
        class="btn confirm block"
        type="button"
        :disabled="submitting"
        @click="$emit('confirm', draft.draft_id)"
      >
        {{ submitting ? '提交中…' : '确认提交工单' }}
      </button>
      <div class="draft-note">
        仅班组长或管理员可确认；确认后才会写入工单库（当前角色：{{ role }}）。
      </div>
    </div>
  </div>
</template>