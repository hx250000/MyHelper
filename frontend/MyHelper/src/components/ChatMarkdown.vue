<script setup>
import { computed } from 'vue'
import { renderChatMarkdown } from '../chatMarkdown.js'

const props = defineProps({ content: { type: String, required: true } })
const html = computed(() => renderChatMarkdown(props.content))
</script>

<template>
  <div class="chat-bubble chat-markdown" v-html="html"></div>
</template>
