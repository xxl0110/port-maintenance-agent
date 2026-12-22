<script setup>
defineProps({
  orders: { type: Array, default: () => [] },
})
defineEmits(['refresh'])
const formatTime = (v) => (v ? String(v).replace('T', ' ').slice(0, 19) : '—')
</script>

<template>
  <div class="orders-head">
    <span>已确认工单 {{ orders.length }} 条</span>
    <button class="btn ghost small" type="button" @click="$emit('refresh')">刷新</button>
  </div>
  <div v-if="!orders.length" class="empty">
    暂无已确认工单。<br />在对话中生成草稿后，以班组长或管理员身份确认提交。
  </div>
  <div v-else class="orders-list">
    <div v-for="o in orders" :key="o.id" class="order-card">
      <div class="order-head">
        <span class="order-no">{{ o.order_no }}</span>
        <span class="order-status">{{ o.status || 'CONFIRMED' }}</span>
      </div>
      <div class="order-title">{{ o.device_name }} · {{ o.part_name || '部位待确认' }}</div>
      <div class="order-meta">项目：{{ o.project_name || '—' }}</div>
      <div class="order-meta">
        起修 {{ o.repair_level || '—' }} / 维修 {{ o.maintenance_level || '—' }} · 负责人 {{ o.suggested_owner || '待定' }}{{ o.owner_no ? `（${o.owner_no}）` : '' }}
      </div>
      <div class="order-meta">
        发起 {{ o.created_by || '—' }} · 确认 {{ o.confirmed_by || '—' }} · {{ formatTime(o.confirmed_at || o.created_at) }}
      </div>
    </div>
  </div>
</template>