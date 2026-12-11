<script setup>
import { onMounted, ref } from 'vue'
import { requestApi } from '../chatApi'
import { useKnowledgeSession } from '../useKnowledgeSession'

const MAX_FILE_BYTES = 4 * 1024 * 1024
const { userId, leaving, signal, checkSavedUser } = useKnowledgeSession()
const documents = ref([])
const loading = ref(true)
const listError = ref('')
const actionError = ref('')
const uploadError = ref('')
const statusMessage = ref('')
const pending = ref(null)
const uploadDialog = ref(null)
const fileInput = ref(null)
const selectedFile = ref(null)
const searchDialog = ref(null)
const searchQuery = ref('')
const searchedQuery = ref('')
const searchResults = ref([])
const searchError = ref('')
const searching = ref(false)
let activeSearch = null

const searchSourceLabels = new Map([
  ['public', '公共库'],
  ['private', '个人库'],
])

async function loadDocuments() {
  if (!checkSavedUser()) return

  loading.value = true
  listError.value = ''
  try {
    const query = new URLSearchParams({ userId })
    const items = await requestApi(`/knowledge/my/documents?${query}`, {
      signal,
      cache: 'no-store',
    })
    if (!Array.isArray(items)) throw new Error('列表响应格式不正确')
    if (!signal.aborted) documents.value = items
  } catch (cause) {
    if (!signal.aborted) listError.value = `无法加载知识库文档：${cause.message}`
  } finally {
    loading.value = false
  }
}

function selectFile(event) {
  selectedFile.value = event.target.files?.[0] ?? null
  uploadError.value = ''
}

function openUploadDialog(event) {
  if (loading.value || listError.value || pending.value || !checkSavedUser()) return
  event.currentTarget.focus()
  uploadDialog.value?.showModal()
}

function closeUploadDialog() {
  if (!pending.value) uploadDialog.value?.close()
}

function handleUploadCancel(event) {
  if (pending.value) event.preventDefault()
}

function resetUpload() {
  selectedFile.value = null
  uploadError.value = ''
  if (fileInput.value) fileInput.value.value = ''
}

function openSearchDialog(event) {
  if (!checkSavedUser()) return
  event.currentTarget.focus()
  searchDialog.value?.showModal()
}

function closeSearchDialog() {
  activeSearch?.abort()
  activeSearch = null
  searching.value = false
  searchQuery.value = ''
  searchedQuery.value = ''
  searchResults.value = []
  searchError.value = ''
  searchDialog.value?.close()
}

function handleSearchEscape(event) {
  if (event.isComposing) return
  // 搜索框默认会先用 Escape 清空输入；这里让它直接关闭弹窗。
  event.preventDefault()
  closeSearchDialog()
}

async function searchKnowledge() {
  const query = searchQuery.value.trim()
  if (!query || searching.value || !checkSavedUser()) return

  const controller = new AbortController()
  activeSearch = controller
  const requestSignal = AbortSignal.any([signal, controller.signal])
  searching.value = true
  searchedQuery.value = query
  searchError.value = ''
  searchResults.value = []

  try {
    const params = new URLSearchParams({ query, userId })
    const items = await requestApi(`/knowledge/search/global?${params}`, {
      signal: requestSignal,
      cache: 'no-store',
    })
    if (!Array.isArray(items)) throw new Error('搜索响应格式不正确')
    if (!requestSignal.aborted && checkSavedUser()) searchResults.value = items
  } catch (cause) {
    if (!requestSignal.aborted) searchError.value = `搜索失败：${cause.message}`
  } finally {
    if (activeSearch === controller) {
      activeSearch = null
      searching.value = false
    }
  }
}

async function runMutation(action, filename, request) {
  const error = action === '上传' ? uploadError : actionError
  pending.value = { action, filename }
  error.value = ''
  statusMessage.value = ''
  try {
    await request()
    if (!checkSavedUser()) return
    if (action === '上传') uploadDialog.value?.close()
    statusMessage.value = `已${action}「${filename}」。`
    await loadDocuments()
  } catch (cause) {
    if (!signal.aborted) error.value = `${action}「${filename}」失败：${cause.message}`
  } finally {
    pending.value = null
  }
}

async function uploadDocument() {
  const file = selectedFile.value
  if (!file || loading.value || listError.value || pending.value || !checkSavedUser()) return

  if (!file.name.toLowerCase().endsWith('.md') || file.size === 0 || file.size > MAX_FILE_BYTES) {
    uploadError.value = '请选择不超过 4 MB 的非空 Markdown（.md）文件。'
    return
  }
  if (
    documents.value.some((document) => document.filename === file.name) &&
    !window.confirm(`个人知识库已有「${file.name}」。要上传并替换原有索引吗？`)
  )
    return

  const body = new FormData()
  body.set('userId', userId)
  body.set('file', file)
  await runMutation('上传', file.name, () =>
    requestApi('/knowledge/my/documents', { method: 'POST', body, signal }),
  )
}

async function deleteDocument(filename) {
  if (loading.value || pending.value || !checkSavedUser()) return
  if (!window.confirm(`确定从个人知识库删除「${filename}」及其全部索引切片吗？`)) return

  const query = new URLSearchParams({ userId, filename })
  await runMutation('删除', filename, () =>
    requestApi(`/knowledge/my/delete?${query}`, { method: 'DELETE', signal }),
  )
}

onMounted(loadDocuments)
</script>

<template>
  <main v-if="!leaving" class="knowledge-page" aria-labelledby="knowledge-title">
    <div class="knowledge-content">
      <RouterLink class="knowledge-back" :to="{ name: 'chat' }">← 返回聊天</RouterLink>
      <header class="knowledge-page-header">
        <h2 id="knowledge-title">知识库管理</h2>
        <button
          type="button"
          class="knowledge-button"
          aria-haspopup="dialog"
          @click="openSearchDialog"
        >
          全局搜索
        </button>
      </header>

      <section class="knowledge-library" aria-labelledby="knowledge-library-title">
        <header class="knowledge-library-header">
          <div>
            <h3 id="knowledge-library-title">个人知识库</h3>
            <p>当前用户的 Markdown 文档</p>
          </div>
          <button
            type="button"
            class="knowledge-button"
            aria-haspopup="dialog"
            :aria-disabled="loading || Boolean(listError || pending)"
            @click="openUploadDialog"
          >
            添加文档
          </button>
        </header>

        <div v-if="actionError" class="knowledge-error">
          <p role="alert">{{ actionError }}</p>
        </div>
        <p v-if="statusMessage" role="status">{{ statusMessage }}</p>

        <p v-if="loading" role="status">正在加载文档…</p>
        <div v-else-if="listError" class="knowledge-error">
          <p role="alert">{{ listError }}</p>
          <button type="button" @click="loadDocuments">重试</button>
        </div>
        <p v-else-if="!documents.length" role="status">个人知识库暂无文档。</p>
        <table v-else>
          <caption>
            共
            {{
              documents.length
            }}
            份文档
          </caption>
          <thead>
            <tr>
              <th scope="col">文件名</th>
              <th scope="col">切片数</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="document in documents" :key="document.filename">
              <td>
                <RouterLink
                  class="knowledge-document"
                  :to="{ name: 'knowledge-preview', query: { filename: document.filename } }"
                >
                  {{ document.filename }}
                </RouterLink>
              </td>
              <td>{{ document.chunkCount }}</td>
              <td>
                <button
                  type="button"
                  class="knowledge-delete"
                  :aria-label="`删除 ${document.filename}`"
                  :disabled="Boolean(pending)"
                  @click="deleteDocument(document.filename)"
                >
                  {{
                    pending?.action === '删除' && pending.filename === document.filename
                      ? '删除中…'
                      : '删除'
                  }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </section>

      <dialog
        ref="uploadDialog"
        class="knowledge-dialog"
        aria-labelledby="knowledge-upload-title"
        @cancel="handleUploadCancel"
        @close="resetUpload"
      >
        <form class="knowledge-upload" @submit.prevent="uploadDocument">
          <h3 id="knowledge-upload-title">添加 Markdown 文档</h3>
          <p id="knowledge-file-hint">仅支持 .md 文件，最大 4 MB；同名文件会替换原有索引。</p>
          <label for="knowledge-file">选择文件</label>
          <input
            id="knowledge-file"
            ref="fileInput"
            type="file"
            accept=".md"
            aria-describedby="knowledge-file-hint"
            :disabled="Boolean(pending)"
            autofocus
            @change="selectFile"
          />
          <div v-if="uploadError" class="knowledge-error">
            <p role="alert">{{ uploadError }}</p>
          </div>
          <p v-if="pending?.action === '上传'" role="status">正在上传并建立索引…</p>
          <div class="knowledge-upload-controls">
            <button
              type="button"
              class="knowledge-button knowledge-secondary"
              :disabled="Boolean(pending)"
              @click="closeUploadDialog"
            >
              取消
            </button>
            <button
              type="submit"
              class="knowledge-button"
              :disabled="!selectedFile || loading || Boolean(listError || pending)"
            >
              上传
            </button>
          </div>
        </form>
      </dialog>

      <dialog
        ref="searchDialog"
        class="knowledge-dialog knowledge-search-dialog"
        aria-labelledby="knowledge-search-title"
        @cancel.prevent="closeSearchDialog"
        @keydown.esc="handleSearchEscape"
      >
        <header class="knowledge-search-header">
          <h3 id="knowledge-search-title">全局搜索</h3>
          <button
            type="button"
            class="knowledge-button knowledge-secondary"
            @click="closeSearchDialog"
          >
            关闭
          </button>
        </header>
        <p id="knowledge-search-hint">同时搜索公共知识库和你的个人知识库。</p>
        <form class="knowledge-search-form" @submit.prevent="searchKnowledge">
          <label for="knowledge-search-query">搜索内容</label>
          <div class="knowledge-search-controls">
            <input
              id="knowledge-search-query"
              v-model="searchQuery"
              type="search"
              aria-describedby="knowledge-search-hint"
              placeholder="输入关键词或问题"
              autofocus
            />
            <button
              type="submit"
              class="knowledge-button"
              :disabled="searching || !searchQuery.trim()"
            >
              搜索
            </button>
          </div>
        </form>

        <p v-if="searching" role="status">正在搜索…</p>
        <div v-else-if="searchError" class="knowledge-error">
          <p role="alert">{{ searchError }}</p>
        </div>
        <template v-else-if="searchedQuery">
          <p class="knowledge-search-status" role="status">
            「{{ searchedQuery }}」{{
              searchResults.length ? `找到 ${searchResults.length} 个片段` : '未找到匹配的片段'
            }}
          </p>
          <ol v-if="searchResults.length" class="knowledge-search-results" aria-label="搜索结果">
            <li v-for="item in searchResults" :key="item.id">
              <div class="knowledge-search-source">
                <span>{{
                  searchSourceLabels.get(item.metadata?.knowledge_type) ?? '未知来源'
                }}</span>
                <strong>{{ item.metadata?.source || '未命名文档' }}</strong>
              </div>
              <p class="knowledge-search-snippet">{{ item.text }}</p>
            </li>
          </ol>
        </template>
      </dialog>
    </div>
  </main>
</template>

<style scoped src="../assets/knowledge.css"></style>

<style scoped>
.knowledge-page-header,
.knowledge-library-header,
.knowledge-search-header {
  display: flex;
  flex-wrap: wrap;
  gap: 0.75rem;
  align-items: center;
  justify-content: space-between;
}

.knowledge-page-header {
  margin: 0.75rem 0 1.25rem;
}

.knowledge-page-header h2,
.knowledge-library-header h3,
.knowledge-search-header h3 {
  margin: 0;
}

.knowledge-dialog {
  box-sizing: border-box;
  width: min(28rem, calc(100% - 2rem));
  padding: clamp(1rem, 4vw, 1.5rem);
  border: 1px solid #cbd8cd;
  border-radius: 14px;
  background: #fff;
  color: inherit;
  box-shadow: 0 12px 40px #22342d30;
}

.knowledge-dialog::backdrop {
  background: #22342d66;
}

.knowledge-upload h3 {
  margin: 0;
}

.knowledge-upload p {
  margin: 0.5rem 0;
}

.knowledge-upload label {
  display: block;
  margin-top: 1rem;
  font-weight: 650;
}

.knowledge-upload-controls {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  align-items: center;
  justify-content: flex-end;
  margin-top: 1.25rem;
}

.knowledge-upload input {
  max-width: 100%;
  margin-top: 0.35rem;
  font: inherit;
}

.knowledge-search-dialog {
  width: min(42rem, calc(100% - 2rem));
  max-height: calc(100% - 2rem);
  overscroll-behavior: contain;
}

.knowledge-search-dialog > p {
  margin: 0.65rem 0 1rem;
}

.knowledge-search-form label {
  display: block;
  margin-bottom: 0.35rem;
  font-weight: 650;
}

.knowledge-search-controls,
.knowledge-search-source {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  align-items: center;
}

.knowledge-search-controls input {
  box-sizing: border-box;
  flex: 1 1 12rem;
  min-width: 0;
  min-height: 36px;
  padding: 0.3rem 0.65rem;
  border: 1px solid #cbd8cd;
  border-radius: 8px;
  background: #fff;
  color: inherit;
  font: inherit;
}

.knowledge-search-status,
.knowledge-search-source strong,
.knowledge-search-snippet {
  overflow-wrap: anywhere;
}

.knowledge-search-results {
  display: grid;
  gap: 0.65rem;
  margin: 0;
  padding: 0;
  list-style: none;
}

.knowledge-search-results li {
  min-width: 0;
  padding: 0.65rem 0.8rem;
  border: 1px solid #e0e4dd;
  border-radius: 9px;
  background: #fafbf7;
}

.knowledge-search-source span {
  padding: 0.1rem 0.45rem;
  border-radius: 4px;
  background: #e1ebe0;
  color: #245546;
  font-size: 0.8rem;
}

.knowledge-search-snippet {
  margin: 0.45rem 0 0;
  white-space: pre-wrap;
}

.knowledge-button,
.knowledge-delete {
  min-height: 36px;
  padding: 0.25rem 0.65rem;
  border: 1px solid #cbd8cd;
  border-radius: 8px;
  background: #e1ebe0;
  color: #245546;
  font: inherit;
  cursor: pointer;
}

.knowledge-secondary {
  background: #fff;
}

.knowledge-delete {
  background: #fff;
  color: #7d3b28;
}

.knowledge-page button:is(:disabled, [aria-disabled='true']) {
  opacity: 0.55;
  cursor: default;
}

.knowledge-library table {
  width: 100%;
  border-collapse: collapse;
  text-align: left;
}

.knowledge-library caption {
  padding-bottom: 0.3rem;
  text-align: left;
}

.knowledge-library :is(th, td) {
  padding: 0.7rem 0.5rem;
  border-bottom: 1px solid #e0e4dd;
  overflow-wrap: anywhere;
}

.knowledge-library :is(th, td):not(:first-child) {
  text-align: right;
  white-space: nowrap;
}

.knowledge-document {
  color: #245546;
  text-underline-offset: 0.15em;
}
</style>
