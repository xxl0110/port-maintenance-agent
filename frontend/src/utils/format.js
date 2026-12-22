export const INTENT_LABELS = {
  work_order_draft: '工单草拟',
  fault_analysis: '故障分析',
  spare_query: '备件查询',
  standard_search: '标准检索',
  device_query: '设备台账',
  clarify: '需要澄清',
}
export const MODE_LABELS = { llm: '大模型', fallback: '本地规则' }
export const TYPE_LABELS = { device: '设备', standard: '标准', order: '历史工单', spare: '备件', stat: '统计' }
export const TYPE_CLASS = { device: 'device', standard: 'standard', order: 'order', spare: 'spare', stat: 'order' }
export const ROLE_HINTS = {
  点检员: '点检员：提问、查看证据、生成工单草稿（不可提交）',
  班组长: '班组长：可确认提交工单草稿',
  管理员: '管理员：可确认提交工单草稿',
}
export const QUICK_PROMPTS = [
  'SL8 接力尾车北侧下方堵料开关缺失，现在只剩南侧了，要停机处理吗？',
  '2026年10月到11月各故障级别的故障次数和停机时长？',
  '装船机 电气 保护开关的检查标准是什么？',
  '限位开关备件价格是多少？',
  '查一下 SL8 的设备台账',
]

export function newSessionId() {
  if (window.crypto?.randomUUID) return 'web-' + crypto.randomUUID().replace(/-/g, '').slice(0, 20)
  return 'web-' + Math.random().toString(36).slice(2, 12) + Date.now().toString(36)
}

export function nowLabel() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

export function escapeHtml(str) {
  return String(str ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

export function formatInline(text) {
  let out = escapeHtml(text)
  out = out.replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
  out = out.replace(/`([^`]+)`/g, '<code>$1</code>')
  return out
}

export function renderAnswer(text) {
  const lines = String(text || '').split(/\r?\n/)
  const html = []
  for (const raw of lines) {
    const line = raw.trimEnd()
    if (!line.trim()) {
      html.push('<div class="ans-line" style="height:4px"></div>')
      continue
    }
    const heading = line.match(/^(【[^】]+】)(.*)$/)
    if (heading) {
      html.push(
        `<div class="ans-line sec"><span class="sec-tag">${escapeHtml(heading[1])}</span>${formatInline(heading[2].replace(/^[\s：:]+/, ''))}</div>`
      )
    } else if (/^\s*[-·•]\s+/.test(line)) {
      html.push(`<div class="ans-line sub">${formatInline(line.replace(/^\s*[-·•]\s+/, '· '))}</div>`)
    } else {
      html.push(`<div class="ans-line">${formatInline(line)}</div>`)
    }
  }
  return `<div class="answer">${html.join('')}</div>`
}