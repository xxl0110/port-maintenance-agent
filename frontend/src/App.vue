<script setup>
import { onMounted } from 'vue'
import AppHeader from './components/AppHeader.vue'
import ChatPanel from './components/ChatPanel.vue'
import SidePanel from './components/SidePanel.vue'
import { useAgent } from './composables/useAgent'

const agent = useAgent()
const {
  role, roleHint, health, overview, orders, deviceHints,
  messages, citations, drafts, traceSteps, traceId, activeTab,
  loading, submittingDraft, flashCitation, quickPrompts, toast, modeNote,
} = agent

onMounted(() => agent.init())
</script>

<template>
  <div class="app">
    <AppHeader :health="health" :overview="overview" />

    <main class="workspace">
      <ChatPanel
        :messages="messages"
        :loading="loading"
        :role="role"
        :role-hint="roleHint"
        :quick-prompts="quickPrompts"
        :device-hints="deviceHints"
        :mode-note="modeNote"
        @send="({ text, deviceHint }) => agent.sendMessage(text, deviceHint)"
        @new-chat="agent.newConversation()"
        @update:role="(r) => agent.applyRole(r, true)"
        @empty="agent.showToast('请输入问题描述')"
        @cite="(idx) => agent.selectCitation(idx)"
        @show-trace="(steps, tid) => agent.showTrace(steps, tid)"
        @show-draft="agent.showDraft()"
      />

      <SidePanel
        v-model:active-tab="activeTab"
        :citations="citations"
        :drafts="drafts"
        :trace-steps="traceSteps"
        :trace-id="traceId"
        :orders="orders"
        :role="role"
        :submitting-draft="submittingDraft"
        :flash-citation="flashCitation"
        @confirm="(id) => agent.confirmDraft(id)"
        @refresh-orders="agent.loadOrders()"
      />
    </main>
  </div>

  <div id="toast" class="toast" :class="{ show: toast.show, error: toast.error }" role="status">{{ toast.msg }}</div>
</template>