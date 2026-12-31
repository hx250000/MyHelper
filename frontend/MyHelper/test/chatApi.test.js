import assert from 'node:assert/strict'
import { test } from 'node:test'
import { getChatHistory, getConversations, postChat, uploadChatFile } from '../src/chatApi.js'

test('reads conversations and history with the Session cookie, without sending a user ID', async (t) => {
  const { signal } = new AbortController()
  const fetch = t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 0, data: [] }),
  )

  await getConversations(signal)
  await getChatHistory(42)
  assert.deepEqual(fetch.mock.calls.map(({ arguments: args }) => args), [
    ['/api/conversation/my', { signal, credentials: 'same-origin' }],
    ['/api/messages/history?conversationId=42', { signal: undefined, credentials: 'same-origin' }],
  ])
})

test('sends the protection header on chat writes and no body when creating a conversation', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 0, data: { id: 42 } }),
  )

  await postChat('/conversation/new')
  await postChat('/chat/send', { conversationId: 42, content: '你好' })

  const [create, send] = fetch.mock.calls.map(({ arguments: args }) => args)
  assert.equal(create[0], '/api/conversation/new')
  assert.equal(create[1].method, 'POST')
  assert.equal(create[1].credentials, 'same-origin')
  assert.deepEqual(create[1].headers, { 'X-Requested-With': 'XMLHttpRequest' })
  assert.equal(Object.hasOwn(create[1], 'body'), false)
  assert.equal(send[0], '/api/chat/send')
  assert.deepEqual(send[1].headers, {
    'X-Requested-With': 'XMLHttpRequest',
    'Content-Type': 'application/json',
  })
  assert.deepEqual(JSON.parse(send[1].body), { conversationId: 42, content: '你好' })
})

test('preserves the HTTP status so expired Sessions and forbidden actions are handled separately', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 40100, message: '请先登录' }, { status: 401 }),
  )
  await assert.rejects(getConversations(), { status: 401, message: '请先登录' })

  fetch.mock.mockImplementation(async () =>
    Response.json({ code: 40300, message: '无权访问该会话' }, { status: 403 }),
  )
  await assert.rejects(getChatHistory(42), { status: 403, message: '无权访问该会话' })
})

test('uploads a chat file with the Session cookie and write protection header', async (t) => {
  const { signal } = new AbortController()
  const fetch = t.mock.method(globalThis, 'fetch', async () =>
    Response.json({
      code: 0,
      data: {
        fileId: 'file-uuid',
        originalName: 'notes.md',
        mimeType: 'text/markdown',
        fileSize: 12,
        status: 'READY',
      },
    }),
  )
  const file = new File(['hello'], 'notes.md', { type: 'text/markdown' })

  const result = await uploadChatFile(file, signal)
  assert.equal(result.fileId, 'file-uuid')
  const [url, options] = fetch.mock.calls[0].arguments
  assert.equal(url, '/api/files/upload')
  assert.equal(options.method, 'POST')
  assert.equal(options.signal, signal)
  assert.equal(options.credentials, 'same-origin')
  assert.deepEqual(options.headers, { 'X-Requested-With': 'XMLHttpRequest' })
  assert.ok(options.body instanceof FormData)
  assert.equal(options.body.get('file').name, 'notes.md')
})
