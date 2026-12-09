const userKey = 'myhelper.userId'

export function getSavedUserId() {
  return localStorage.getItem(userKey)?.trim() ?? ''
}

export function saveUserId(userId) {
  localStorage.setItem(userKey, userId)
}

export function clearSavedUserId() {
  localStorage.removeItem(userKey)
}
