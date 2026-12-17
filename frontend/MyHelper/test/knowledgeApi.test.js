import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  deleteMyDocument,
  getMyDocuments,
  previewMyDocument,
  searchGlobalKnowledge,
  uploadMyDocument,
} from '../src/knowledgeApi.js'

test('personal reads and global search use the Session cookie without sending a user ID', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => Response.json({ code: 0, data: [] }))
  const { signal } = new AbortController()
  const filename = '网络 & DNS+.md'
  await getMyDocuments(signal)
  await previewMyDocument(filename, signal)
  await searchGlobalKnowledge('怎么配置？', signal)

  const requests = fetch.mock.calls.map(({ arguments: [path, options] }) => {
    assert.deepEqual(options, { signal, cache: 'no-store', credentials: 'same-origin' })
    const url = new URL(path, 'http://localhost')
    return [url.pathname, [...url.searchParams]]
  })
  assert.deepEqual(requests, [
    ['/api/knowledge/my/documents', []],
    ['/api/knowledge/my/documents/preview', [['filename', filename]]],
    ['/api/knowledge/search/global', [['query', '怎么配置？']]],
  ])
})

test('personal writes send the protection header and only the file or filename', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ code: 0, data: null }),
  )
  const file = new File(['# DNS'], '网络 & DNS+.md', { type: 'text/markdown' })
  await uploadMyDocument(file)
  await deleteMyDocument(file.name)

  const [[upload, uploadOptions], [deletion, deleteOptions]] = fetch.mock.calls.map(
    ({ arguments: args }) => args,
  )
  assert.equal(upload, '/api/knowledge/my/documents')
  assert.equal(uploadOptions.method, 'POST')
  assert.equal(uploadOptions.credentials, 'same-origin')
  assert.deepEqual(uploadOptions.headers, { 'X-Requested-With': 'XMLHttpRequest' })
  assert.deepEqual([...uploadOptions.body], [['file', file]])

  const deletionUrl = new URL(deletion, 'http://localhost')
  assert.equal(deletionUrl.pathname, '/api/knowledge/my/delete')
  assert.deepEqual([...deletionUrl.searchParams], [['filename', file.name]])
  assert.equal(deleteOptions.method, 'DELETE')
  assert.equal(deleteOptions.credentials, 'same-origin')
  assert.deepEqual(deleteOptions.headers, { 'X-Requested-With': 'XMLHttpRequest' })
  assert.equal(Object.hasOwn(deleteOptions, 'body'), false)
})
