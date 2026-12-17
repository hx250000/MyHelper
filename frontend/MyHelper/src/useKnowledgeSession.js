import { onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { clearSavedUserId, getSavedUserId } from './userSession'

export function useKnowledgeSession() {
  const router = useRouter()
  const userId = getSavedUserId()
  const leaving = ref(false)
  const controller = new AbortController()

  function checkSavedUser() {
    if (controller.signal.aborted) return false
    const savedUserId = getSavedUserId()
    if (savedUserId && savedUserId === userId) return true

    leaving.value = true
    controller.abort()
    if (!savedUserId) void router.replace({ name: 'login' })
    else window.location.reload()
    return false
  }

  function handleUnauthorized(cause) {
    if (cause?.status !== 401) return false
    if (!controller.signal.aborted) {
      if (getSavedUserId() === userId) clearSavedUserId()
      checkSavedUser()
    }
    return true
  }

  onMounted(() => {
    window.addEventListener('storage', checkSavedUser)
    window.addEventListener('pageshow', checkSavedUser)
    checkSavedUser()
  })

  onUnmounted(() => {
    window.removeEventListener('storage', checkSavedUser)
    window.removeEventListener('pageshow', checkSavedUser)
    controller.abort()
  })

  return { leaving, signal: controller.signal, checkSavedUser, handleUnauthorized }
}
