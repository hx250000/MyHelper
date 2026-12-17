import { requestApi, requestProtectedWrite } from './chatApi.js'

export function getMyDocuments(signal) {
  return requestApi('/knowledge/my/documents', { signal, cache: 'no-store' })
}

export function previewMyDocument(filename, signal) {
  const params = new URLSearchParams({ filename })
  return requestApi(`/knowledge/my/documents/preview?${params}`, { signal, cache: 'no-store' })
}

export function searchGlobalKnowledge(query, signal) {
  const params = new URLSearchParams({ query })
  return requestApi(`/knowledge/search/global?${params}`, { signal, cache: 'no-store' })
}

export function uploadMyDocument(file, signal) {
  const body = new FormData()
  body.set('file', file)
  return requestProtectedWrite('/knowledge/my/documents', { method: 'POST', body, signal })
}

export function deleteMyDocument(filename, signal) {
  const params = new URLSearchParams({ filename })
  return requestProtectedWrite(`/knowledge/my/delete?${params}`, { method: 'DELETE', signal })
}
