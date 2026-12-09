export async function api(path, body, signal) {
  const response = await fetch(
    `/api${path}`,
    body === undefined
      ? { signal }
      : {
          signal,
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(body),
        },
  )
  const result = await response.json().catch(() => null)
  if (!response.ok || result?.code !== 0) {
    throw new Error(result?.message || `请求失败（HTTP ${response.status}）`)
  }
  return result.data
}

export function getConversations(userId, signal) {
  const query = new URLSearchParams({ userId })
  return api(`/conversation/my?${query}`, undefined, signal)
}
