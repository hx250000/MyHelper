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
