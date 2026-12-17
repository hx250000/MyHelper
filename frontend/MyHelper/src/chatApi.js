export function api(path, body, signal) {
  return requestApi(
    path,
    body === undefined
      ? { signal }
      : {
          signal,
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(body),
        },
  )
}

export async function requestApi(path, options) {
  const response = await fetch(`/api${path}`, { ...options, credentials: 'same-origin' })
  const result = await response.json().catch(() => null)
  if (!response.ok || result?.code !== 0) {
    throw new Error(result?.message || `请求失败（HTTP ${response.status}）`)
  }
  return result.data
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

export function getConversations(userId, signal) {
  const query = new URLSearchParams({ userId })
  return api(`/conversation/my?${query}`, undefined, signal)
}
