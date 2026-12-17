import assert from 'node:assert/strict'
import { test } from 'node:test'
import { registerUser } from '../src/chatApi.js'
import { getRegistrationError } from '../src/registrationValidation.js'

test('posts only username and password to the registration endpoint', async (t) => {
  const { signal } = new AbortController()
  const account = { id: 'new-user-id', username: '小明' }
  const fetch = t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 0, data: account }, { status: 201 }),
  )

  assert.deepEqual(await registerUser('小明', ' example password ', signal), account)
  assert.deepEqual(fetch.mock.calls[0].arguments, [
    '/api/users/register',
    {
      signal,
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: '小明', password: ' example password ' }),
    },
  ])
})

test('reports a duplicate username from the backend', async (t) => {
  t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 40900, message: '用户名已存在' }, { status: 409 }),
  )

  await assert.rejects(registerUser('小明', 'example-password'), /用户名已存在/)
})

test('rejects blank or too-long usernames', () => {
  assert.equal(
    getRegistrationError('   ', 'example-password', 'example-password'),
    '用户名不能为空',
  )
  const name = 'a'.repeat(65)
  assert.equal(
    getRegistrationError(name, 'example-password', 'example-password'),
    '用户名不能超过 64 个字符',
  )
})

test('validates password length in Unicode code points and UTF-8 bytes', () => {
  const short = '🔑'.repeat(7)
  const max = '密'.repeat(24)
  const oversized = `${max}a`
  assert.equal(getRegistrationError('小明', ' '.repeat(8), ' '.repeat(8)), '密码不能为空')
  assert.equal(getRegistrationError('小明', short, short), '密码至少需要 8 个字符')
  assert.equal(getRegistrationError('小明', max, max), '')
  assert.equal(getRegistrationError('小明', oversized, oversized), '密码不能超过 72 个 UTF-8 字节')
})

test('compares the confirmation exactly without trimming the password', () => {
  assert.equal(getRegistrationError('小明', ' example-password ', ' example-password '), '')
  assert.equal(
    getRegistrationError('小明', ' example-password ', 'example-password'),
    '两次输入的密码不一致',
  )
})
