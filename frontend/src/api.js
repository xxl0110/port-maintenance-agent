export async function api(path, options = {}) {
  const res = await fetch(path, {
    headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
    ...options,
  })
  const text = await res.text()
  let body = null
  if (text) {
    try {
      body = JSON.parse(text)
    } catch {
      body = text
    }
  }
  if (!res.ok) {
    let detail = ''
    if (body && typeof body === 'object') detail = body.detail || body.message || JSON.stringify(body)
    else detail = String(body || '')
    const err = new Error(detail || `请求失败（HTTP ${res.status}）`)
    err.status = res.status
    throw err
  }
  return body
}