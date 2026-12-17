import { requestApi } from './chatApi.js'

// 本地 userId 只用于前端页面状态；真正的 Session Cookie 由浏览器管理。
// 旧版的 myhelper.userId 来自手动输入，不视为已通过密码校验。
const userKey = 'myhelper.passwordLoginUserId'

export function getSavedUserId() {
  return localStorage.getItem(userKey)?.trim() ?? ''
}

export function saveUserId(userId) {
  localStorage.setItem(userKey, userId)
}

export function clearSavedUserId() {
  localStorage.removeItem(userKey)
}

export async function endUserSession() {
  const userId = getSavedUserId()
  await requestApi('/users/logout', { method: 'POST' })

  // 退出期间若其他标签页切换了账号，不清除新账号的本地状态。
  if (getSavedUserId() !== userId) return false
  clearSavedUserId()
  return true
}
