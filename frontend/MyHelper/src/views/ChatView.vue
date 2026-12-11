<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api, getConversations } from '../chatApi'
import { getReferenceSources } from '../chatReferences'
import ChatMarkdown from '../components/ChatMarkdown.vue'
import { clearSavedUserId, getSavedUserId } from '../userSession'

const router = useRouter()
const defaultTitle = '新对话'
const titleRefreshTimeout = 120_000
const pendingTitles = new Map()
let titleRefreshTimer = null
let titleRefreshRequest = null
let disposed = false
const savedUserId = getSavedUserId()
const leaving = ref(false)
const activeUserId = ref('')
const username = ref('')
const conversations = ref([])
const conversationId = ref(null)
const messages = ref([])
const draft = ref('')
const pendingMessage = ref('')
const busy = ref(false)
const error = ref('')
const sidebarOpen = ref(false)
const messagePane = ref(null)

const canChat = computed(() => Boolean(activeUserId.value))
const currentTitle = computed(
  () => conversations.value.find(({ id }) => id === conversationId.value)?.title || defaultTitle,
)

watch(
  [messages, () => messages.value.length, pendingMessage],
  () => {
    if (messagePane.value) messagePane.value.scrollTop = messagePane.value.scrollHeight
  },
  { flush: 'post' },
)

function getHistory(user, id) {
  const query = new URLSearchParams({ userId: user, conversationId: id })
  return api(`/messages/history?${query}`)
}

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

  const user = activeUserId.value
  const request = new AbortController()
  titleRefreshRequest = request
  const abortTimer = setTimeout(() => request.abort(), 5000)
  try {
    const data = await getConversations(user, request.signal)
    if (request.signal.aborted || activeUserId.value !== user) return

    for (const { id, title } of data.conversations) {
      if (!pendingTitles.has(id) || !title || title === defaultTitle) continue
      const conversation = conversations.value.find((item) => item.id === id)
      if (conversation) conversation.title = title
      pendingTitles.delete(id)
    }
  } catch {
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

function logout() {
  clearSavedUserId()
  return goToLogin()
}

function checkSavedUser() {
  const userId = getSavedUserId()
  if (!userId) void goToLogin()
  else if (userId !== savedUserId) window.location.reload()
}

async function openChat() {
  if (!savedUserId) return

  busy.value = true
  error.value = ''
  try {
    const data = await getConversations(savedUserId)
    const items = [...data.conversations].sort((a, b) => b.id - a.id)
    const latest = items[0]?.id ?? null
    const history = latest === null ? [] : await getHistory(savedUserId, latest)

    conversations.value = items
    conversationId.value = latest
    messages.value = history
    username.value = data.username
    activeUserId.value = savedUserId
    sidebarOpen.value = false
  } catch (cause) {
    error.value = `无法打开聊天：${cause.message}`
  } finally {
    busy.value = false
  }
}

function startChat() {
  if (busy.value || !canChat.value) return
  conversationId.value = null
  messages.value = []
  draft.value = ''
  error.value = ''
  sidebarOpen.value = false
}

async function selectChat(id) {
  if (busy.value || !canChat.value) return

  busy.value = true
  error.value = ''
  try {
    messages.value = await getHistory(activeUserId.value, id)
    if (conversationId.value !== id) draft.value = ''
    conversationId.value = id
    sidebarOpen.value = false
  } catch (cause) {
    error.value = `无法读取历史：${cause.message}`
  } finally {
    busy.value = false
  }
}

async function send() {
  const user = activeUserId.value
  const content = draft.value.trim()
  if (busy.value || !canChat.value || !content) return

  busy.value = true
  error.value = ''
  pendingMessage.value = content
  try {
    if (conversationId.value === null) {
      const conversation = await api('/conversation/new', { userId: user })
      conversationId.value = conversation.id
      conversations.value.unshift(conversation)
    }
    const reply = await api('/chat/send', {
      userId: user,
      conversationId: conversationId.value,
      content,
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
  } catch (cause) {
    error.value = `未收到回复：${cause.message}`
    if (conversationId.value !== null) {
      draft.value = ''
      pendingMessage.value = ''
      try {
        messages.value = await getHistory(user, conversationId.value)
        error.value += '。已刷新历史，请确认消息状态后再发送。'
      } catch {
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
  openChat()
})
onUnmounted(() => {
  disposed = true
  window.removeEventListener('storage', checkSavedUser)
  window.removeEventListener('pageshow', checkSavedUser)
  stopTitleRefresh()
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

      <button class="chat-new" type="button" :disabled="busy || !canChat" @click="startChat">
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
        <ul v-if="canChat && conversations.length" class="chat-conversations">
          <li v-for="conversation in conversations" :key="conversation.id">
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
        <button class="chat-logout" type="button" @click="logout">退出登录</button>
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
        <div v-if="error" class="chat-error" role="alert">{{ error }}</div>
        <form class="chat-composer" @submit.prevent="send">
          <textarea
            v-model="draft"
            aria-label="消息"
            rows="2"
            :placeholder="canChat ? '给 MyHelper 发消息…' : '聊天未连接'"
            :disabled="busy || !canChat"
            @keydown.enter="handleEnter"
          ></textarea>
          <button type="submit" aria-label="发送消息" :disabled="busy || !canChat || !draft.trim()">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 19V5m-6 6 6-6 6 6" /></svg>
          </button>
        </form>
        <p class="chat-composer-hint">
          <kbd>Enter</kbd> 发送 <span aria-hidden="true">·</span> <kbd>Shift</kbd> +
          <kbd>Enter</kbd> 换行
        </p>
      </div>
    </main>
  </div>
</template>

<style src="../assets/chat.css"></style>
