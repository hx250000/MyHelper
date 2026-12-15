<script setup>
import { onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { getConversations } from '../chatApi'
import { saveUserId } from '../userSession'

const router = useRouter()
const userId = ref('')
const busy = ref(false)
const error = ref('')
const controller = new AbortController()

async function login() {
  const id = userId.value.trim()
  if (busy.value || !id) return

  busy.value = true
  error.value = ''
  try {
    // 后端尚未提供登录鉴权，复用现有接口确认用户 ID 存在。
    await getConversations(id, controller.signal)
    if (controller.signal.aborted) return

    saveUserId(id)
    await router.replace({ name: 'chat' })
  } catch (cause) {
    if (!controller.signal.aborted) error.value = `无法登录：${cause.message}`
  } finally {
    busy.value = false
  }
}

onUnmounted(() => controller.abort())
</script>

<template>
  <main class="login-page" aria-labelledby="login-title">
    <section class="login-card">
      <header>
        <img src="/myhelper.svg" alt="" width="48" height="48" />
        <h1 id="login-title">登录 MyHelper</h1>
        <p>输入已有的用户 ID，即可进入聊天。</p>
      </header>

      <form class="login-form" @submit.prevent="login">
        <div class="login-field">
          <label for="login-user-id">用户 ID</label>
          <input
            id="login-user-id"
            v-model.trim="userId"
            autocomplete="off"
            placeholder="输入用户 ID"
            maxlength="16"
            :disabled="busy"
            required
          />
        </div>

        <div class="login-field">
          <label for="login-password">密码 <span>暂未启用</span></label>
          <input id="login-password" type="password" placeholder="当前无需密码" disabled />
        </div>

        <p v-if="error" class="login-error" role="alert">{{ error }}</p>
        <button type="submit" :disabled="busy || !userId">{{ busy ? '登录中…' : '登录' }}</button>
      </form>
    </section>
  </main>
</template>

<style scoped>
.login-page {
  --ink: #22342d;
  --muted: #596960;
  --accent: #245546;
  display: grid;
  min-height: 100%;
  min-height: 100dvh;
  place-items: center;
  padding: 1.25rem;
  box-sizing: border-box;
  background: #faf9f5;
  color: var(--ink);
  font:
    15px/1.5 -apple-system,
    BlinkMacSystemFont,
    'PingFang SC',
    'Microsoft YaHei',
    sans-serif;
}

.login-card {
  width: min(100%, 27rem);
  padding: clamp(1.25rem, 5vw, 2rem);
  box-sizing: border-box;
  border: 1px solid #e0e4dd;
  border-radius: 20px;
  background: #fff;
  box-shadow: 0 12px 36px #243c2e0b;
}

.login-card header {
  margin-bottom: 1.5rem;
}

.login-card h1 {
  margin: 0.4rem 0 0.25rem;
  font-size: 1.65rem;
  letter-spacing: -0.03em;
}

.login-card header p {
  margin: 0;
  color: var(--muted);
}

.login-form,
.login-field {
  display: grid;
  gap: 1rem;
}

.login-field {
  gap: 0.35rem;
}

.login-field label {
  font-size: 0.88rem;
  font-weight: 650;
}

.login-field label span {
  margin-inline-start: 0.3rem;
  color: var(--muted);
  font-size: 0.75rem;
  font-weight: 400;
}

.login-form input,
.login-form button {
  min-width: 0;
  border: 1px solid #d0d9ce;
  border-radius: 9px;
  font: inherit;
}

.login-form input {
  min-height: 44px;
  padding-inline: 0.8rem;
  background: #fafbf7;
  color: inherit;
}

.login-form input:disabled {
  background: #f0f2ec;
}

.login-form button {
  min-height: 40px;
  border-color: transparent;
  background: var(--accent);
  color: #fff;
  font-weight: 650;
  cursor: pointer;
}

.login-form button:not(:disabled):hover {
  background: #1c4539;
}

.login-form button:disabled {
  background: #e6ece5;
  color: var(--muted);
  cursor: default;
}

.login-error {
  margin: 0;
  padding: 0.55rem 0.7rem;
  border-radius: 9px;
  background: #fdf2eb;
  color: #7d3b28;
  overflow-wrap: anywhere;
}

.login-page :focus-visible {
  outline: 2px solid #53846e;
  outline-offset: 3px;
}
</style>
