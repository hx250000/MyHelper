import assert from 'node:assert/strict'
import { test } from 'node:test'
import { loginUser } from '../src/chatApi.js'
import { clearSavedUserId, endUserSession, getSavedUserId, saveUserId } from '../src/userSession.js'

test('posts credentials unchanged and returns the server-provided user ID', async (t) => {
  const { signal } = new AbortController()
  const fetch = t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 0, data: { userId: 'server-issued-id', username: '小明' } }),
  )

  assert.equal(await loginUser('小明', ' example password ', signal), 'server-issued-id')
  assert.deepEqual(fetch.mock.calls[0].arguments, [
    '/api/users/login',
    {
      signal,
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: '小明', password: ' example password ' }),
    },
  ])
})

test('rejects invalid credentials with the backend error message', async (t) => {
  t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 40100, message: '用户名或密码错误' }, { status: 401 }),
  )

  await assert.rejects(loginUser('小明', 'invalid-password'), /用户名或密码错误/)
})

test('rejects a success response without a usable user ID', async (t) => {
  t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 0, data: { username: '小明' } }),
  )

  await assert.rejects(loginUser('小明', 'example-password'), /登录响应缺少用户 ID/)
})

test('does not treat the legacy ID-only login as a current login', (t) => {
  mockStorage(t, [['myhelper.userId', 'legacy-id']])

  assert.equal(getSavedUserId(), '')
  saveUserId('server-issued-id')
  assert.equal(getSavedUserId(), 'server-issued-id')
  clearSavedUserId()
  assert.equal(getSavedUserId(), '')
})

test('posts a bodyless logout with cookies and clears the local user only after success', async (t) => {
  mockStorage(t)
  saveUserId('server-issued-id')
  const response = Promise.withResolvers()
  const fetch = t.mock.method(globalThis, 'fetch', () => response.promise)

  const logout = endUserSession()
  assert.deepEqual(fetch.mock.calls[0].arguments, [
    '/api/users/logout',
    { method: 'POST', credentials: 'same-origin' },
  ])
  assert.equal(getSavedUserId(), 'server-issued-id')

  response.resolve(Response.json({ code: 0, data: null }))
  assert.equal(await logout, true)
  assert.equal(getSavedUserId(), '')
})

test('keeps the local user when logout is rejected', async (t) => {
  mockStorage(t)
  saveUserId('server-issued-id')
  t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 40300, message: '不允许跨来源退出登录' }, { status: 403 }),
  )

  await assert.rejects(endUserSession(), /不允许跨来源退出登录/)
  assert.equal(getSavedUserId(), 'server-issued-id')
})

test('keeps a newer local user if another tab switched accounts during logout', async (t) => {
  mockStorage(t)
  saveUserId('original-user-id')
  const response = Promise.withResolvers()
  t.mock.method(globalThis, 'fetch', () => response.promise)

  const logout = endUserSession()
  saveUserId('replacement-user-id')
  response.resolve(Response.json({ code: 0, data: null }))

  assert.equal(await logout, false)
  assert.equal(getSavedUserId(), 'replacement-user-id')
})

function mockStorage(t, initialEntries = []) {
  const entries = new Map(initialEntries)
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
  Object.defineProperty(globalThis, 'localStorage', {
    configurable: true,
    value: {
      getItem: (key) => entries.get(key) ?? null,
      setItem: (key, value) => entries.set(key, value),
      removeItem: (key) => entries.delete(key),
    },
  })
  t.after(() => {
    if (previous) Object.defineProperty(globalThis, 'localStorage', previous)
    else delete globalThis.localStorage
  })
}
