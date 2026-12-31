<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getChatHistory, getConversations, postChat, uploadChatFile } from '../chatApi'
import { getReferenceSources } from '../chatReferences'
import ChatMarkdown from '../components/ChatMarkdown.vue'
import { clearSavedUserId, endUserSession, getSavedUserId } from '../userSession'

const router = useRouter()
const route = useRoute()
const defaultTitle = '新对话'
const maxChatFiles = 5
const maxChatFileBytes = 32 * 1024 * 1024
const titleRefreshTimeout = 120_000
const pendingTitles = new Map()
let titleRefreshTimer = null
let titleRefreshRequest = null
let disposed = false
const savedUserId = getSavedUserId()
const leaving = ref(false)
const loggingOut = ref(false)
const logoutError = ref('')
const canChat = ref(false)
const username = ref('')
const conversations = ref([])
const conversationId = ref(null)
const messages = ref([])
const draft = ref('')
const fileIds = ref([])
const uploadedFiles = ref([])
const pendingMessage = ref('')
const busy = ref(false)
const uploadingFiles = ref(false)
const error = ref('')
const uploadError = ref('')
const sidebarOpen = ref(false)
const messagePane = ref(null)
const composerInput = ref(null)
const fileInput = ref(null)
const uploadController = new AbortController()
const newChatButton = ref(null)
const conversationMenu = shallowRef(null)
const menuElement = ref(null)
const actionDialog = ref(null)
const conversationAction = ref(null)
const newTitle = ref('')
const actionError = ref('')

const currentTitle = computed(
  () => conversations.value.find(({ id }) => id === conversationId.value)?.title || defaultTitle,
)

function updateConversationRoute(id) {
  const query = { ...route.query }
  if (id === null || id === undefined) delete query.conversationId
  else query.conversationId = String(id)

  const currentId = typeof route.query.conversationId === 'string' ? route.query.conversationId : ''
  const nextId = id === null || id === undefined ? '' : String(id)
  if (currentId === nextId) return Promise.resolve()
  return router.replace({ name: 'chat', query })
}

function getRequestedConversation() {
  const requestedId = route.query.conversationId
  if (typeof requestedId !== 'string' || !requestedId.trim()) return null
  return conversations.value.find(({ id }) => String(id) === requestedId.trim()) ?? null
}

watch(
  [messages, () => messages.value.length, pendingMessage],
  () => {
    if (messagePane.value) messagePane.value.scrollTop = messagePane.value.scrollHeight
  },
  { flush: 'post' },
)

function watchForTitle(id) {
  if (disposed) return
  pendingTitles.set(id, performance.now() + titleRefreshTimeout)
  scheduleTitleRefresh(1000)
}

function scheduleTitleRefresh(delay) {
  if (titleRefreshTimer !== null || titleRefreshRequest !== null || !pendingTitles.size) return
  titleRefreshTimer = setTimeout(refreshTitles, delay)
}

async function refreshTitles() {
  titleRefreshTimer = null
  for (const [id, expiresAt] of pendingTitles) {
    if (performance.now() >= expiresAt) pendingTitles.delete(id)
  }
  if (!pendingTitles.size) return

  const request = new AbortController()
  titleRefreshRequest = request
  const abortTimer = setTimeout(() => request.abort(), 5000)
  try {
    const data = await getConversations(request.signal)
    if (request.signal.aborted || getSavedUserId() !== savedUserId) return

    for (const { id, title } of data.conversations) {
      if (!pendingTitles.has(id) || !title || title === defaultTitle) continue
      const conversation = conversations.value.find((item) => item.id === id)
      if (conversation) conversation.title = title
      pendingTitles.delete(id)
    }
  } catch (cause) {
    handleUnauthorized(cause)
    // 标题刷新失败时保留现有标题，不打断正文或弹出聊天错误。
  } finally {
    clearTimeout(abortTimer)
    if (titleRefreshRequest === request) {
      titleRefreshRequest = null
      scheduleTitleRefresh(5000)
    }
  }
}

function stopTitleRefresh() {
  clearTimeout(titleRefreshTimer)
  titleRefreshTimer = null
  titleRefreshRequest?.abort()
  titleRefreshRequest = null
  pendingTitles.clear()
}

function goToLogin() {
  leaving.value = true
  stopTitleRefresh()
  return router.replace({ name: 'login' })
}

async function logout() {
  if (loggingOut.value || leaving.value) return

  loggingOut.value = true
  logoutError.value = ''
  try {
    if (await endUserSession()) await goToLogin()
  } catch (cause) {
    logoutError.value = `无法退出登录：${cause.message}，请重试。`
  } finally {
    loggingOut.value = false
  }
}

function checkSavedUser() {
  const userId = getSavedUserId()
  if (!userId) void goToLogin()
  else if (userId !== savedUserId) window.location.reload()
}

function handleUnauthorized(cause) {
  if (cause?.status !== 401) return false
  if (!disposed && !leaving.value) {
    if (getSavedUserId() === savedUserId) clearSavedUserId()
    checkSavedUser()
  }
  return true
}

async function openChat() {
  if (!savedUserId) return

  busy.value = true
  error.value = ''
  try {
    const data = await getConversations()
    conversations.value = [...data.conversations].sort((a, b) => b.id - a.id)
    username.value = data.username
    canChat.value = true
    sidebarOpen.value = false

    const requestedConversation = getRequestedConversation()
    if (requestedConversation) {
      try {
        messages.value = await getChatHistory(requestedConversation.id)
        conversationId.value = requestedConversation.id
      } catch (cause) {
        if (handleUnauthorized(cause)) return
        error.value = `无法读取历史：${cause.message}`
        if (cause?.status === 404) await updateConversationRoute(null)
      }
    } else if (route.query.conversationId) {
      // The conversation may have been deleted in another tab or session.
      await updateConversationRoute(null)
    }
  } catch (cause) {
    if (handleUnauthorized(cause)) return
    error.value = `无法打开聊天：${cause.message}`
  } finally {
    busy.value = false
  }
}

function startChat() {
  if (busy.value || uploadingFiles.value || !canChat.value) return
  resetChat()
}

function resetChat() {
  conversationId.value = null
  messages.value = []
  draft.value = ''
  fileIds.value = []
  uploadedFiles.value = []
  error.value = ''
  uploadError.value = ''
  sidebarOpen.value = false
  void updateConversationRoute(null)
}

function formatFileSize(size) {
  if (!Number.isFinite(size) || size < 1024) return `${size || 0} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / (1024 * 1024)).toFixed(1)} MB`
}

function fileDownloadUrl(fileId) {
  return `/api/files/${encodeURIComponent(fileId)}/download`
}

async function handleFileSelection(event) {
  const selected = [...(event.target.files ?? [])]
  event.target.value = ''
  if (!selected.length || busy.value || uploadingFiles.value || !canChat.value) return

  const availableSlots = maxChatFiles - fileIds.value.length
  if (availableSlots < selected.length) {
    uploadError.value = `每条消息最多选择 ${maxChatFiles} 个文件，还可以添加 ${Math.max(availableSlots, 0)} 个。`
    return
  }

  uploadingFiles.value = true
  uploadError.value = ''
  try {
    for (const file of selected) {
      if (file.size <= 0) throw new Error(`文件「${file.name}」不能为空`)
      if (file.size > maxChatFileBytes) {
        throw new Error(`文件「${file.name}」超过 32 MB 大小限制`)
      }

      const uploaded = await uploadChatFile(file, uploadController.signal)
      const fileId = typeof uploaded?.fileId === 'string' ? uploaded.fileId.trim() : ''
      if (!fileId) throw new Error(`文件「${file.name}」上传响应缺少 fileId`)
      fileIds.value.push(fileId)
      uploadedFiles.value.push({
        fileId,
        originalName: uploaded.originalName || file.name,
        mimeType: uploaded.mimeType || file.type || 'application/octet-stream',
        fileSize: uploaded.fileSize ?? file.size,
      })
    }
  } catch (cause) {
    if (!uploadController.signal.aborted && !handleUnauthorized(cause)) {
      uploadError.value = `文件上传失败：${cause.message}`
    }
  } finally {
    uploadingFiles.value = false
  }
}

function removeUploadedFile(fileId) {
  if (busy.value || uploadingFiles.value) return
  fileIds.value = fileIds.value.filter((id) => id !== fileId)
  uploadedFiles.value = uploadedFiles.value.filter((file) => file.fileId !== fileId)
}

async function openConversationMenu(event, id) {
  if (busy.value) return
  const contextClick = event.type === 'contextmenu'
  const trigger = contextClick
    ? event.currentTarget.querySelector('.chat-conversation-options')
    : event.currentTarget
  if (!contextClick && conversationMenu.value?.id === id) {
    closeConversationMenu(true)
    return
  }

  const anchor = trigger.getBoundingClientRect()
  const usePointer = contextClick && (event.clientX !== 0 || event.clientY !== 0)
  const x = usePointer ? event.clientX : anchor.left
  const y = usePointer ? event.clientY : anchor.bottom + 4
  const menu = { id, trigger }
  conversationMenu.value = menu
  await nextTick()
  if (conversationMenu.value !== menu || !menuElement.value) return

  const popup = menuElement.value
  const { clientWidth, clientHeight } = document.documentElement
  const inset = 8
  popup.style.left = `${Math.max(inset, Math.min(x, clientWidth - popup.offsetWidth - inset))}px`
  popup.style.top = `${Math.max(inset, Math.min(y, clientHeight - popup.offsetHeight - inset))}px`
  popup.querySelector('button')?.focus({ preventScroll: true })
}

function closeConversationMenu(restoreFocus = false) {
  const menu = conversationMenu.value
  conversationMenu.value = null
  if (restoreFocus) menu?.trigger.focus({ preventScroll: true })
}

function dismissMenuOnOutsidePress(event) {
  const menu = conversationMenu.value
  if (menu && !menuElement.value?.contains(event.target) && !menu.trigger.contains(event.target)) {
    closeConversationMenu()
  }
}

function dismissMenuOnResize() {
  closeConversationMenu()
}

function handleMenuKey(event) {
  const items = [...event.currentTarget.querySelectorAll('button')]
  const index = items.indexOf(event.target)
  const last = items.length - 1
  let next
  if (event.key === 'ArrowDown') next = (index + 1) % items.length
  else if (event.key === 'ArrowUp') next = index <= 0 ? last : index - 1
  else if (event.key === 'Home') next = 0
  else if (event.key === 'End') next = last
  else return
  event.preventDefault()
  items[next]?.focus()
}

async function openConversationAction(kind) {
  const menu = conversationMenu.value
  closeConversationMenu(true)
  const conversation = conversations.value.find(({ id }) => id === menu?.id)
  if (!conversation || busy.value) return

  conversationAction.value = { kind, conversation, returnFocus: menu.trigger }
  newTitle.value = conversation.title || defaultTitle
  actionError.value = ''
  await nextTick()
  actionDialog.value?.showModal()
  if (kind === 'rename') actionDialog.value?.querySelector('input')?.select()
}

function cancelConversationAction() {
  if (!busy.value) actionDialog.value?.close()
}

function finishConversationAction() {
  const target = conversationAction.value?.returnFocus
  conversationAction.value = null
  target?.focus({ preventScroll: true })
}

async function submitConversationAction() {
  const action = conversationAction.value
  if (!action || busy.value) return
  const { kind, conversation } = action
  const { id } = conversation
  const title = newTitle.value.trim()
  actionError.value = ''
  if (kind === 'rename' && (!title || [...title].length > 255)) {
    actionError.value = title ? '标题不能超过 255 个字符' : '请输入会话标题'
    return
  }

  const payload = { conversationId: id }
  busy.value = true
  try {
    if (kind === 'rename') {
      conversation.title = await postChat('/conversation/rename', { ...payload, newName: title })
    } else {
      await postChat('/conversation/delete', payload)
      conversations.value = conversations.value.filter((item) => item.id !== id)
      if (conversationId.value === id) {
        resetChat()
        action.returnFocus = composerInput.value
      } else {
        action.returnFocus = newChatButton.value
      }
    }
    pendingTitles.delete(id)
    actionDialog.value?.close()
  } catch (cause) {
    if (handleUnauthorized(cause)) return
    actionError.value = `${kind === 'rename' ? '重命名' : '删除'}失败：${cause.message}`
  } finally {
    busy.value = false
  }
}

async function selectChat(id) {
  if (busy.value || uploadingFiles.value || !canChat.value) return

  busy.value = true
  error.value = ''
  try {
    messages.value = await getChatHistory(id)
    if (conversationId.value !== id) draft.value = ''
    fileIds.value = []
    uploadedFiles.value = []
    uploadError.value = ''
    conversationId.value = id
    sidebarOpen.value = false
    await updateConversationRoute(id)
  } catch (cause) {
    if (handleUnauthorized(cause)) return
    error.value = `无法读取历史：${cause.message}`
  } finally {
    busy.value = false
  }
}

async function send() {
  const content = draft.value.trim()
  if (busy.value || uploadingFiles.value || !canChat.value || !content) return

  busy.value = true
  error.value = ''
  pendingMessage.value = content
  try {
    if (conversationId.value === null) {
      const conversation = await postChat('/conversation/new')
      conversationId.value = conversation.id
      conversations.value.unshift(conversation)
      await updateConversationRoute(conversation.id)
    }
    const reply = await postChat('/chat/send', {
      conversationId: conversationId.value,
      content,
      fileIds: [...fileIds.value],
    })
    messages.value.push(reply.userMessage, {
      ...reply.assistantMessage,
      referenceSources:
        reply.assistantMessage.referenceSources ?? getReferenceSources(reply.references),
    })
    if (reply.conversationTitle) {
      const conversation = conversations.value.find(({ id }) => id === conversationId.value)
      if (conversation) conversation.title = reply.conversationTitle
    }
    if (reply.conversationTitlePending) watchForTitle(conversationId.value)
    draft.value = ''
    fileIds.value = []
    uploadedFiles.value = []
    uploadError.value = ''
  } catch (cause) {
    if (handleUnauthorized(cause)) return
    error.value = `未收到回复：${cause.message}`
    if (conversationId.value !== null) {
      draft.value = ''
      pendingMessage.value = ''
      try {
        messages.value = await getChatHistory(conversationId.value)
        error.value += '。已刷新历史，请确认消息状态后再发送。'
      } catch (historyError) {
        if (handleUnauthorized(historyError)) return
        error.value += '。请重新打开聊天确认消息状态，不要直接重发。'
      }
    }
  } finally {
    pendingMessage.value = ''
    busy.value = false
  }
}

function handleEnter(event) {
  if (event.shiftKey || event.isComposing || event.keyCode === 229) return
  event.preventDefault()
  send()
}

onMounted(() => {
  window.addEventListener('storage', checkSavedUser)
  window.addEventListener('pageshow', checkSavedUser)
  window.addEventListener('pointerdown', dismissMenuOnOutsidePress)
  window.addEventListener('resize', dismissMenuOnResize)
  openChat()
})
onUnmounted(() => {
  disposed = true
  window.removeEventListener('storage', checkSavedUser)
  window.removeEventListener('pageshow', checkSavedUser)
  window.removeEventListener('pointerdown', dismissMenuOnOutsidePress)
  window.removeEventListener('resize', dismissMenuOnResize)
  stopTitleRefresh()
  uploadController.abort()
})
</script>

<template>
  <div
    v-if="!leaving"
    class="chat-workspace"
    :class="{ 'chat-workspace--sidebar-open': sidebarOpen }"
  >
    <aside id="chat-sidebar" class="chat-sidebar" aria-label="会话侧栏">
      <div class="chat-brand">
        <img src="/myhelper.svg" alt="" width="40" height="40" />
        <div>
          <div class="chat-brand-name">MyHelper</div>
          <div class="chat-brand-caption">个人助手</div>
        </div>
      </div>

      <button
        ref="newChatButton"
        class="chat-new"
        type="button"
        :disabled="busy || uploadingFiles || !canChat"
        @click="startChat"
      >
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5v14M5 12h14" /></svg>
        新对话
      </button>

      <RouterLink class="chat-knowledge" :to="{ name: 'knowledge' }">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M5 5h12a2 2 0 0 1 2 2v13H7a2 2 0 0 1-2-2zm0 13a2 2 0 0 1 2-2h12M9 9h6" />
        </svg>
        知识库管理
      </RouterLink>

      <nav class="chat-recent" aria-label="历史会话">
        <h2>历史会话</h2>
        <ul
          v-if="canChat && conversations.length"
          class="chat-conversations"
          @scroll.passive="closeConversationMenu()"
        >
          <li
            v-for="conversation in conversations"
            :key="conversation.id"
            @contextmenu.prevent="openConversationMenu($event, conversation.id)"
          >
            <button
              type="button"
              :aria-current="conversation.id === conversationId ? 'true' : undefined"
              :disabled="busy"
              @click="selectChat(conversation.id)"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M5 5.5h14v11H9l-4 3z" />
              </svg>
              <span>{{ conversation.title || defaultTitle }}</span>
            </button>
            <button
              class="chat-conversation-options"
              type="button"
              aria-haspopup="menu"
              :aria-expanded="conversationMenu?.id === conversation.id"
              :aria-label="`更多操作：${conversation.title || defaultTitle}`"
              :disabled="busy"
              @click="openConversationMenu($event, conversation.id)"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <circle cx="5" cy="12" r="1" />
                <circle cx="12" cy="12" r="1" />
                <circle cx="19" cy="12" r="1" />
              </svg>
            </button>
          </li>
        </ul>
        <p v-else>
          {{ canChat ? '还没有历史会话' : busy ? '正在加载历史会话…' : '无法显示历史会话' }}
        </p>
      </nav>
    </aside>

    <main class="chat-main">
      <header class="chat-header">
        <button
          class="chat-menu"
          type="button"
          :aria-expanded="sidebarOpen"
          aria-controls="chat-sidebar"
          :aria-label="sidebarOpen ? '关闭侧栏' : '打开侧栏'"
          @click="sidebarOpen = !sidebarOpen"
        >
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M4 5.5h16v13H4zM9 5.5v13" />
          </svg>
        </button>
        <h1>{{ canChat ? currentTitle : '聊天' }}</h1>
        <span
          class="chat-connection"
          :class="{ 'chat-connection--ready': canChat }"
          :title="canChat ? username : undefined"
        >
          <span>{{ canChat ? username : busy ? '正在连接' : '未连接' }}</span>
        </span>
        <button class="chat-logout" type="button" :disabled="loggingOut" @click="logout">
          {{ loggingOut ? '退出中…' : '退出登录' }}
        </button>
      </header>

      <section ref="messagePane" class="chat-pane" aria-label="聊天记录">
        <div v-if="canChat && (messages.length || pendingMessage)" class="chat-log" role="log">
          <div
            v-for="message in messages"
            :key="message.id"
            class="chat-turn"
            :class="{ 'chat-turn--user': message.role === 'user' }"
          >
            <img v-if="message.role !== 'user'" src="/myhelper.svg" alt="" width="32" height="32" />
            <div class="chat-turn-body">
              <p class="chat-turn-name">{{ message.role === 'user' ? '你' : 'MyHelper' }}</p>
              <ChatMarkdown :content="message.content" />
              <div
                v-if="message.attachments?.length"
                class="chat-attachments"
                :aria-label="message.role === 'user' ? '用户附件' : '助手附件'"
              >
                <a
                  v-for="attachment in message.attachments"
                  :key="attachment.fileId"
                  class="chat-attachment"
                  :href="fileDownloadUrl(attachment.fileId)"
                  :download="attachment.originalName || undefined"
                >
                  <svg viewBox="0 0 24 24" aria-hidden="true">
                    <path d="M6 3.5h8l4 4V20.5H6zM14 3.5v4h4M9 12h6M9 15.5h6" />
                  </svg>
                  <span class="chat-attachment-details">
                    <strong>{{ attachment.originalName || '未命名附件' }}</strong>
                    <small>{{ formatFileSize(attachment.fileSize) }}</small>
                  </span>
                </a>
              </div>
              <details
                v-if="message.role === 'assistant' && message.referenceSources?.length"
                class="chat-references"
              >
                <summary>参考文档 · {{ message.referenceSources.length }} 篇</summary>
                <ul>
                  <li v-for="source in message.referenceSources" :key="source">{{ source }}</li>
                </ul>
              </details>
            </div>
          </div>
          <template v-if="pendingMessage">
            <div class="chat-turn chat-turn--user">
              <div class="chat-turn-body">
                <p class="chat-turn-name">你</p>
                <ChatMarkdown :content="pendingMessage" />
              </div>
            </div>
            <div class="chat-turn">
              <img src="/myhelper.svg" alt="" width="32" height="32" />
              <div class="chat-turn-body">
                <p class="chat-turn-name">MyHelper</p>
                <p class="chat-bubble chat-bubble--pending" role="status">正在回复…</p>
              </div>
            </div>
          </template>
        </div>

        <div v-else class="chat-empty">
          <img src="/myhelper.svg" alt="" width="56" height="56" />
          <p class="chat-empty-kicker">MYHELPER · 个人助手</p>
          <h2>今天想聊点什么？</h2>
          <p>
            {{
              canChat
                ? '从一个问题开始，或说说你正在做的事。'
                : busy
                  ? '正在加载聊天…'
                  : '暂时无法打开聊天。'
            }}
          </p>
        </div>
      </section>

      <div class="chat-footer">
        <div v-if="logoutError" class="chat-error" role="alert">{{ logoutError }}</div>
        <div v-if="error" class="chat-error" role="alert">{{ error }}</div>
        <form
          class="chat-composer"
          :class="{ 'chat-composer--has-files': uploadedFiles.length }"
          @submit.prevent="send"
        >
          <div v-if="uploadedFiles.length" class="chat-uploaded-files" aria-label="已上传附件">
            <span
              v-for="file in uploadedFiles"
              :key="file.fileId"
              class="chat-uploaded-file"
              :title="file.originalName"
            >
              <span class="chat-uploaded-file-name">{{ file.originalName }}</span>
              <small>{{ formatFileSize(file.fileSize) }}</small>
              <button
                type="button"
                :aria-label="`移除附件 ${file.originalName}`"
                :disabled="busy || uploadingFiles"
                @click="removeUploadedFile(file.fileId)"
              >
                ×
              </button>
            </span>
          </div>
          <textarea
            v-model="draft"
            ref="composerInput"
            aria-label="消息"
            rows="1"
            :placeholder="canChat ? '给 MyHelper 发消息…' : '聊天未连接'"
            :disabled="busy || !canChat"
            @keydown.enter="handleEnter"
          ></textarea>
          <input
            ref="fileInput"
            class="chat-file-input"
            type="file"
            multiple
            accept=".jpg,.jpeg,.png,.webp,.txt,.md,.markdown,.csv,.html,.htm,.json,.xml,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx"
            :disabled="busy || uploadingFiles || !canChat"
            @change="handleFileSelection"
          />
          <button
            class="chat-attach"
            type="button"
            aria-label="选择附件"
            title="选择附件"
            :disabled="busy || uploadingFiles || !canChat || fileIds.length >= maxChatFiles"
            @click="fileInput?.click()"
          >
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M12 5v14M5 12h14" />
            </svg>
          </button>
          <button type="submit" aria-label="发送消息" :disabled="busy || !canChat || !draft.trim()">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 19V5m-6 6 6-6 6 6" /></svg>
          </button>
        </form>
        <p v-if="uploadingFiles" class="chat-upload-status" role="status">正在上传附件…</p>
        <p v-else-if="uploadError" class="chat-error" role="alert">{{ uploadError }}</p>
        <p class="chat-composer-hint">
          <kbd>Enter</kbd> 发送 <span aria-hidden="true">·</span> <kbd>Shift</kbd> +
          <kbd>Enter</kbd> 换行
        </p>
      </div>
    </main>

    <div
      v-if="conversationMenu"
      ref="menuElement"
      class="chat-conversation-menu"
      role="menu"
      aria-label="会话操作"
      @keydown="handleMenuKey"
      @keydown.esc.stop.prevent="closeConversationMenu(true)"
      @keydown.tab="closeConversationMenu(true)"
    >
      <button type="button" role="menuitem" tabindex="-1" @click="openConversationAction('rename')">
        重命名
      </button>
      <button type="button" role="menuitem" tabindex="-1" @click="openConversationAction('delete')">
        删除
      </button>
    </div>

    <dialog
      ref="actionDialog"
      class="chat-action-dialog"
      aria-labelledby="chat-action-title"
      @cancel.prevent="cancelConversationAction"
      @close="finishConversationAction"
    >
      <form v-if="conversationAction" @submit.prevent="submitConversationAction">
        <h2 id="chat-action-title">
          {{ conversationAction.kind === 'rename' ? '重命名会话' : '删除会话？' }}
        </h2>
        <label v-if="conversationAction.kind === 'rename'">
          会话名称
          <input v-model="newTitle" type="text" :disabled="busy" />
        </label>
        <p v-else>
          「{{ conversationAction.conversation.title || defaultTitle }}」将从历史会话列表中移除。
        </p>
        <p v-if="actionError" class="chat-error" role="alert">{{ actionError }}</p>
        <div class="chat-action-buttons">
          <button type="button" :disabled="busy" @click="cancelConversationAction">取消</button>
          <button
            class="chat-action-confirm"
            :class="{ 'chat-action-confirm--delete': conversationAction.kind === 'delete' }"
            type="submit"
            :disabled="busy"
          >
            {{ busy ? '处理中…' : conversationAction.kind === 'rename' ? '保存' : '删除' }}
          </button>
        </div>
      </form>
    </dialog>
  </div>
</template>

<style src="../assets/chat.css"></style>
