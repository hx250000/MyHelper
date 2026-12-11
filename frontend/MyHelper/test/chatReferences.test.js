import assert from 'node:assert/strict'
import { test } from 'node:test'
import { getReferenceSources } from '../src/chatReferences.js'

test('keeps unique document names in the order returned, without section titles', () => {
  const sources = getReferenceSources([
    { source: '网络 & DNS+.md', sectionTitle: '配置' },
    { source: '入门指南.md', sectionTitle: null },
    { source: '网络 & DNS+.md', sectionTitle: '排查' },
  ])

  assert.deepEqual(sources, ['网络 & DNS+.md', '入门指南.md'])
})

test('returns no sources when references are missing or contain no usable names', () => {
  assert.deepEqual(getReferenceSources(undefined), [])
  assert.deepEqual(getReferenceSources(null), [])
  assert.deepEqual(getReferenceSources([]), [])
  assert.deepEqual(getReferenceSources([null, {}, { source: ' ' }, { source: 1 }]), [])
})
