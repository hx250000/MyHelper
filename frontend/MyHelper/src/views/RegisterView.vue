<script setup>
import { onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { registerUser } from '../chatApi'
import { getRegistrationError } from '../registrationValidation'
import '../assets/auth.css'

const router = useRouter()
const username = ref('')
const password = ref('')
const confirmation = ref('')
const busy = ref(false)
const error = ref('')
const controller = new AbortController()

async function register() {
  if (busy.value) return

  const name = username.value.trim()
  error.value = getRegistrationError(name, password.value, confirmation.value)
  if (error.value) return

  busy.value = true
  try {
    await registerUser(name, password.value, controller.signal)
    if (controller.signal.aborted) return

    password.value = ''
    confirmation.value = ''
    await router.replace({ name: 'login', state: { registeredUsername: name } })
  } catch (cause) {
    if (!controller.signal.aborted) error.value = `无法注册：${cause.message}`
  } finally {
    busy.value = false
  }
}

onUnmounted(() => controller.abort())
</script>

<template>
  <main class="auth-page" aria-labelledby="register-title">
    <section class="auth-card">
      <header>
        <img src="/myhelper.svg" alt="" width="48" height="48" />
        <h1 id="register-title">注册 MyHelper</h1>
        <p>创建账号后，即可使用用户名和密码登录。</p>
      </header>

      <form class="auth-form" @submit.prevent="register">
        <div class="auth-field">
          <label for="register-username">用户名</label>
          <input
            id="register-username"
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
          <label for="register-password">密码</label>
          <input
            id="register-password"
            v-model="password"
            name="password"
            type="password"
            autocomplete="new-password"
            aria-describedby="register-password-hint"
            placeholder="设置密码"
            :disabled="busy"
            required
          />
          <p id="register-password-hint" class="auth-hint">
            至少 8 个字符，最多 72 个 UTF-8 字节。
          </p>
        </div>

        <div class="auth-field">
          <label for="register-confirmation">确认密码</label>
          <input
            id="register-confirmation"
            v-model="confirmation"
            name="password-confirmation"
            type="password"
            autocomplete="new-password"
            placeholder="再次输入密码"
            :disabled="busy"
            required
          />
        </div>

        <p v-if="error" class="auth-error" role="alert">{{ error }}</p>
        <button type="submit" :disabled="busy || !username || !password || !confirmation">
          {{ busy ? '注册中…' : '注册' }}
        </button>
      </form>

      <p class="auth-switch">
        已有账号？ <RouterLink :to="{ name: 'login' }">返回登录</RouterLink>
      </p>
    </section>
  </main>
</template>
