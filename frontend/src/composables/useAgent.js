import { ref, reactive, computed } from 'vue'
import { api } from '../api'
import { newSessionId, nowLabel, ROLE_HINTS, QUICK_PROMPTS } from '../utils/format'

let msgSeq = 0
const nextId = () => `m-${Date.now()}-${++msgSeq}`

function welcomeMessage() {
  return {
    id: nextId(),
    role: 'assistant',
    time: nowLabel(),
    data: {
      intent: 'clarify',
      mode: 'fallback',
      status: 'ok',
      elapsed_ms: 0,
      steps: [],
      citations: [],
      answer: [
        '你好，我是港口设备检修智能体，面向设备点检、检修决策与工单草拟场景。',
        '【可以这样问我】',
        '- 现场异常：SL8 接力尾车北侧下方堵料开关缺失，现在只剩南侧了，要停机处理吗？',
        '- 检修标准：装船机 电气 保护开关的检查标准是什么？',
        '- 故障统计：2026年10月到11月各故障级别的故障次数和停机时长？',
        '- 备件与台账：限位开关备件价格是多少？／查一下 SL8 的设备台账',
        '【工作方式】',
        '我会先定位设备台账与检查标准，再检索历史工单，最后生成工单草稿；草稿不会自动落库，需班组长或管理员在右侧确认提交。所有结论均附带引用出处与工具调用轨迹。',
      ].join('\n'),
    },
  }
}

export function useAgent() {
  const sessionId = ref(localStorage.getItem('pma_session_id') || newSessionId())
  const role = ref(localStorage.getItem('pma_role') || '点检员')
  const roleHint = computed(() => ROLE_HINTS[role.value] || '')

  const health = ref(null)
  const overview = ref({})
  const orders = ref([])
  const deviceHints = ref([])
  const messages = ref([welcomeMessage()])
  const citations = ref([])
  const drafts = ref([])
  const traceSteps = ref([])
  const traceId = ref(null)
  const activeTab = ref('evidence')
  const loading = ref(false)
  const submittingDraft = ref(null)
  const flashCitation = ref(null)
  const quickPrompts = QUICK_PROMPTS
  const toast = reactive({ show: false, msg: '', error: false })

  let toastTimer = null
  function showToast(msg, isError = false) {
    toast.msg = msg
    toast.error = isError
    toast.show = true
    clearTimeout(toastTimer)
    toastTimer = setTimeout(() => (toast.show = false), 3200)
  }

  const modeNote = computed(() => {
    const h = health.value
    if (!h) return '无法连接后端服务，请确认后端已启动（Java 8080 / Python 8000）'
    if (h.llm_enabled) {
      return `大模型模式（${h.llm_model}）· 向量化 ${h.embedding_backend} · 工具步数上限 ${h.max_steps}`
    }
    return `本地规则降级模式（未配置 LLM_API_KEY）· 向量化 ${h.embedding_backend} · 工具步数上限 ${h.max_steps}`
  })

  function applyRole(next, notify = false) {
    role.value = next
    localStorage.setItem('pma_role', next)
    if (notify) {
      showToast(`已切换为 ${next}：${next === '点检员' ? '可提问与查看草稿' : '可确认提交工单草稿'}`)
    }
  }

  async function loadHealth() {
    try {
      health.value = await api('/api/health')
      if (health.value.mysql === false && health.value.mysql_error) {
        showToast('MySQL 连接异常：' + health.value.mysql_error, true)
      }
    } catch {
      health.value = null
    }
  }

  async function loadOverview() {
    try {
      overview.value = await api('/api/overview')
    } catch {
      /* 概览失败不影响对话 */
    }
  }

  async function loadOrders() {
    try {
      orders.value = await api('/api/work-orders?limit=50')
    } catch (err) {
      orders.value = []
      showToast('工单列表加载失败：' + err.message, true)
    }
  }

  async function loadDeviceHints() {
    try {
      deviceHints.value = await api('/api/devices/search?q=SL&limit=40')
    } catch {
      /* 联想失败可忽略 */
    }
  }

  async function init() {
    applyRole(role.value)
    await Promise.all([loadHealth(), loadOverview(), loadOrders(), loadDeviceHints()])
  }

  async function sendMessage(text, deviceHint = '') {
    if (loading.value) return
    const message = String(text || '').trim()
    if (!message) {
      showToast('请输入问题描述')
      return
    }
    loading.value = true
    messages.value.push({ id: nextId(), role: 'user', text: message, time: nowLabel() })
    const loadingId = nextId()
    messages.value.push({ id: loadingId, role: 'assistant', loading: true, time: nowLabel() })

    try {
      const data = await api('/api/chat', {
        method: 'POST',
        body: JSON.stringify({
          message,
          session_id: sessionId.value,
          role: role.value,
          device_hint: deviceHint.trim() || null,
        }),
      })
      if (data.session_id) {
        sessionId.value = data.session_id
        localStorage.setItem('pma_session_id', sessionId.value)
      }
      const idx = messages.value.findIndex((m) => m.id === loadingId)
      const rendered = { id: loadingId, role: 'assistant', data, time: nowLabel() }
      if (idx >= 0) messages.value.splice(idx, 1, rendered)
      else messages.value.push(rendered)

      citations.value = data.citations || []
      if (data.draft?.draft_id && !drafts.value.some((d) => d.draft_id === data.draft.draft_id)) {
        drafts.value.push({ ...data.draft })
      }
      traceSteps.value = data.steps || []
      traceId.value = data.trace_id || null
      if (data.draft) activeTab.value = 'evidence'
      if (data.validation && data.validation.passed === false) {
        showToast('结果校验提示：' + (data.validation.issues || []).join('；'), true)
      }
    } catch (err) {
      const idx = messages.value.findIndex((m) => m.id === loadingId)
      const failed = { id: loadingId, role: 'assistant', error: err.message || '请求失败', time: nowLabel() }
      if (idx >= 0) messages.value.splice(idx, 1, failed)
      else messages.value.push(failed)
      showToast('请求失败：' + (err.message || '未知错误'), true)
    } finally {
      loading.value = false
    }
  }

  async function confirmDraft(draftId) {
    const draft = drafts.value.find((d) => d.draft_id === draftId)
    if (!draft || draft.status === 'CONFIRMED' || submittingDraft.value) return
    submittingDraft.value = draftId
    try {
      const order = await api('/api/work-orders/confirm', {
        method: 'POST',
        body: JSON.stringify({
          draft_id: draftId,
          confirmed_by: `${role.value}（网页端）`,
          role: role.value,
        }),
      })
      draft.status = 'CONFIRMED'
      draft.order_no = order.order_no
      draft.confirmed_by = order.confirmed_by
      showToast(`工单已确认并落库：${order.order_no}`)
      await Promise.all([loadOrders(), loadOverview()])
    } catch (err) {
      const prefix = err.status === 403 ? '权限不足：' : err.status === 404 ? '草稿不可用：' : '提交失败：'
      showToast(prefix + err.message, true)
    } finally {
      submittingDraft.value = null
    }
  }

  async function newConversation() {
    if (loading.value) return
    const old = sessionId.value
    sessionId.value = newSessionId()
    localStorage.setItem('pma_session_id', sessionId.value)
    if (old) {
      try {
        await api(`/api/sessions/${encodeURIComponent(old)}`, { method: 'DELETE' })
      } catch {
        /* 忽略清理失败 */
      }
    }
    messages.value = [welcomeMessage()]
    citations.value = []
    drafts.value = []
    traceSteps.value = []
    traceId.value = null
    activeTab.value = 'evidence'
  }

  function showTrace(steps, tid) {
    traceSteps.value = steps || []
    traceId.value = tid || null
    activeTab.value = 'trace'
  }

  function showDraft() {
    activeTab.value = 'evidence'
  }

  function selectCitation(index) {
    activeTab.value = 'evidence'
    flashCitation.value = { index, at: Date.now() }
  }

  return {
    sessionId, role, roleHint, health, overview, orders, deviceHints,
    messages, citations, drafts, traceSteps, traceId, activeTab,
    loading, submittingDraft, flashCitation, quickPrompts, toast, modeNote,
    init, sendMessage, confirmDraft, newConversation, applyRole,
    showTrace, showDraft, selectCitation, loadOrders, showToast,
  }
}