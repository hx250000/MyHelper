<script setup>
import { onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { loginUser } from '../chatApi'
import { saveUserId } from '../userSession'
import '../assets/auth.css'

const router = useRouter()
const { registeredUsername } = router.options.history.state
const initialUsername = typeof registeredUsername === 'string' ? registeredUsername : ''
const username = ref(initialUsername)
const password = ref('')
const busy = ref(false)
const error = ref('')
const controller = new AbortController()

async function login() {
  const name = username.value.trim()
  if (busy.value || !name || !password.value) return

  busy.value = true
  error.value = ''
  try {
    const userId = await loginUser(name, password.value, controller.signal)
    if (controller.signal.aborted) return

    password.value = ''
    saveUserId(userId)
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
  <main class="auth-page" aria-labelledby="login-title">
    <section class="auth-card">
      <header>
        <img src="/myhelper.svg" alt="" width="48" height="48" />
        <h1 id="login-title">登录 MyHelper</h1>
        <p>使用已注册的用户名和密码进入聊天。</p>
      </header>

      <p v-if="initialUsername" class="auth-status" role="status">注册成功，请登录。</p>

      <form class="auth-form" @submit.prevent="login">
        <div class="auth-field">
          <label for="login-username">用户名</label>
          <input
            id="login-username"
            v-model.trim="username"
            name="username"
            autocomplete="username"
            placeholder="输入用户名"
            maxlength="64"
            :disabled="busy"
            required
          />
        </div>

        <div class="auth-field">
          <label for="login-password">密码</label>
          <input
            id="login-password"
            v-model="password"
            name="password"
            type="password"
            autocomplete="current-password"
            placeholder="输入密码"
            :disabled="busy"
            required
          />
        </div>

        <p v-if="error" class="auth-error" role="alert">{{ error }}</p>
        <button type="submit" :disabled="busy || !username || !password">
          {{ busy ? '登录中…' : '登录' }}
        </button>
      </form>

      <p class="auth-switch">
        还没有账号？ <RouterLink :to="{ name: 'register' }">注册账号</RouterLink>
      </p>
    </section>
  </main>
</template>
