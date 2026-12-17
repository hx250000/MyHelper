<script setup>
import { computed, ref, watch } from 'vue'
import { api } from '../chatApi'
import { previewMyDocument } from '../knowledgeApi'
import { useKnowledgeSession } from '../useKnowledgeSession'

const props = defineProps({
  filename: { type: String, required: true },
  library: { type: String, default: 'personal' },
})
const { leaving, signal, checkSavedUser, handleUnauthorized } = useKnowledgeSession()
const chunks = ref([])
const loading = ref(false)
const error = ref('')
const retries = ref(0)
const hasLegacyChunks = computed(() => chunks.value.some(({ chunkIndex }) => chunkIndex == null))

watch(
  [() => props.filename, () => props.library, retries],
  async ([filename, library], _, onCleanup) => {
    if (!checkSavedUser()) return

    chunks.value = []
    error.value = ''
    loading.value = Boolean(filename.trim())
    if (!loading.value) return

    const request = new AbortController()
    onCleanup(() => request.abort())
    const requestSignal = AbortSignal.any([signal, request.signal])
    const publicLibrary = library === 'public'
    try {
      const items = publicLibrary
        ? await api(
            `/knowledge/public/documents/preview?${new URLSearchParams({ filename })}`,
            undefined,
            requestSignal,
          )
        : await previewMyDocument(filename, requestSignal)
      if (!Array.isArray(items)) throw new Error('预览响应格式不正确')
      if (!requestSignal.aborted && (publicLibrary || checkSavedUser())) chunks.value = items
    } catch (cause) {
      if (!requestSignal.aborted && (publicLibrary || !handleUnauthorized(cause))) {
        error.value = `无法加载索引预览：${cause.message}`
      }
    } finally {
      if (!requestSignal.aborted) loading.value = false
    }
  },
  { immediate: true },
)
</script>

<template>
  <main v-if="!leaving" class="knowledge-page" aria-labelledby="knowledge-preview-title">
    <div class="knowledge-content">
      <RouterLink
        class="knowledge-back"
        :to="{ name: 'knowledge', query: { library: library === 'public' ? 'public' : undefined } }"
      >
        ← 返回知识库
      </RouterLink>
      <h1 id="knowledge-preview-title">
        {{ library === 'public' ? '公共知识库 · 索引预览' : '索引预览' }}
      </h1>

      <section class="knowledge-library" aria-labelledby="knowledge-preview-filename">
        <header>
          <h2 id="knowledge-preview-filename">{{ filename.trim() ? filename : '未指定文档' }}</h2>
          <p>这里只展示已索引的 Markdown 片段，不是上传的完整原文。</p>
        </header>

        <p v-if="!filename.trim()">请返回知识库并选择要预览的文档。</p>
        <p v-else-if="loading" role="status">正在加载索引片段…</p>
        <div v-else-if="error" class="knowledge-error">
          <p role="alert">{{ error }}</p>
          <button type="button" @click="retries++">重试</button>
        </div>
        <p v-else-if="!chunks.length" role="status">该文档没有可预览的索引片段。</p>
        <template v-else>
          <p>共 {{ chunks.length }} 个片段</p>
          <p v-if="hasLegacyChunks">部分旧片段未记录顺序，显示顺序可能与原文不同。</p>
          <ol class="knowledge-chunks" aria-label="已索引片段">
            <li v-for="(chunk, index) in chunks" :key="chunk.id">
              <h3>片段 {{ index + 1 }}</h3>
              <pre>{{ chunk.text }}</pre>
            </li>
          </ol>
        </template>
      </section>
    </div>
  </main>
</template>

<style scoped src="../assets/knowledge.css"></style>

<style scoped>
.knowledge-chunks {
  display: grid;
  gap: 0.75rem;
  margin: 1rem 0 0;
  padding: 0;
  list-style: none;
}

.knowledge-chunks li {
  min-width: 0;
  padding: 0.75rem 1rem;
  border: 1px solid #e0e4dd;
  border-radius: 9px;
  background: #fafbf7;
}

.knowledge-chunks h3 {
  margin: 0 0 0.5rem;
  color: #245546;
  font-size: 0.9rem;
}

.knowledge-chunks pre {
  margin: 0;
  font: inherit;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
</style>
