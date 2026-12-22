<script setup>
defineProps({
  health: { type: Object, default: null },
  overview: { type: Object, default: {} },
})
</script>

<template>
  <header class="topbar">
    <div class="brand">
      <div class="brand-mark" aria-hidden="true">
        <svg viewBox="0 0 48 48" width="38" height="38" fill="none">
          <rect x="3" y="3" width="42" height="42" rx="11" fill="rgba(255,255,255,.08)" stroke="rgba(255,255,255,.35)" />
          <path d="M11 31h26M15 31V18l9-6 9 6v13M20 31v-8h8v8" stroke="#7fe0d4" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
          <circle cx="34" cy="15" r="3.2" stroke="#f0b35a" stroke-width="2" />
        </svg>
      </div>
      <div class="brand-text">
        <h1>港口设备检修智能体</h1>
        <p>黄骅港设备管理平台 · 装船机 / 翻车机 / 皮带机 / 取料机 / 堆料机</p>
      </div>
    </div>
    <div class="topbar-meta">
      <span v-if="!health" class="status-pill err"><i class="dot"></i><span>后端未连接</span></span>
      <template v-else>
        <span
          class="status-pill"
          :class="health.status !== 'ok' ? 'err' : health.llm_enabled ? 'ok' : 'warn'"
        >
          <i class="dot"></i>
          <span>{{ health.status !== 'ok' ? '数据库连接异常' : health.llm_enabled ? `大模型模式 · ${health.llm_model || 'LLM'}` : '本地规则降级模式' }}</span>
        </span>
        <span class="status-pill" :class="health.cache_ok ? 'ok' : 'warn'">
          <i class="dot"></i>
          <span>{{ health.cache_ok ? `缓存 ${health.cache_backend}` : '缓存不可用（内存降级）' }}</span>
        </span>
        <span class="status-pill ok"><i class="dot"></i><span>向量索引 {{ health.vector_index_size || 0 }} 条</span></span>
      </template>
    </div>
  </header>

  <div class="dataset-bar" aria-label="数据概览">
    <span>设备台账 <b>{{ overview.counts?.equipment ?? '—' }}</b></span>
    <span>检查标准 <b>{{ overview.counts?.check_standard ?? '—' }}</b></span>
    <span>历史工单 <b>{{ overview.counts?.maintenance_order ?? '—' }}</b></span>
    <span>备件 <b>{{ overview.counts?.spare_part ?? '—' }}</b></span>
    <span>人员 <b>{{ overview.counts?.staff ?? '—' }}</b></span>
    <span>已确认工单 <b>{{ overview.counts?.work_order ?? '—' }}</b></span>
    <span class="dataset-note">数据来源：国家能源集团黄骅港务设备管理平台 2026-10 至 2026-11 真实导出</span>
  </div>
</template>