const PROTECTED_WRITE_HEADERS = { 'X-Requested-With': 'XMLHttpRequest' }

export function api(path, body, signal) {
  return body === undefined ? requestApi(path, { signal }) : postJson(path, body, signal)
}

function postJson(path, body, signal, headers = {}) {
  const options = { method: 'POST', signal, headers }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    options.body = JSON.stringify(body)
  }
  return requestApi(path, options)
}

export async function requestApi(path, options) {
  const response = await fetch(`/api${path}`, { ...options, credentials: 'same-origin' })
  const result = await response.json().catch(() => null)
  if (!response.ok || result?.code !== 0) {
    const error = new Error(result?.message || `请求失败（HTTP ${response.status}）`)
    error.status = response.status
    throw error
  }
  return result.data
}

export function requestProtectedWrite(path, options) {
  return requestApi(path, {
    ...options,
    headers: { ...options.headers, ...PROTECTED_WRITE_HEADERS },
  })
}

export async function loginUser(username, password, signal) {
  const data = await api('/users/login', { username, password }, signal)
  const userId = typeof data?.userId === 'string' ? data.userId.trim() : ''
  if (!userId) throw new Error('登录响应缺少用户 ID')
  return userId
}

export function registerUser(username, password, signal) {
  return api('/users/register', { username, password }, signal)
}

export function getConversations(signal) {
  return api('/conversation/my', undefined, signal)
}

export function getChatHistory(conversationId) {
  const query = new URLSearchParams({ conversationId })
  return api(`/messages/history?${query}`)
}

export function postChat(path, body) {
  return postJson(path, body, undefined, { ...PROTECTED_WRITE_HEADERS })
}

export function uploadChatFile(file, signal) {
  const body = new FormData()
  body.set('file', file)
  return requestProtectedWrite('/files/upload', {
    method: 'POST',
    body,
    signal,
  })
}
