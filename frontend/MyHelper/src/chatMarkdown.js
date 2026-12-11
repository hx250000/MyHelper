import MarkdownIt from 'markdown-it'

const markdown = new MarkdownIt({ html: false, breaks: true, linkify: true })

markdown.renderer.rules.link_open = (tokens, idx, options, _env, renderer) => {
  tokens[idx].attrSet('target', '_blank')
  tokens[idx].attrSet('rel', 'noopener noreferrer')
  return renderer.renderToken(tokens, idx, options)
}

// Keep image descriptions without making automatic requests to URLs in chat messages.
markdown.renderer.rules.image = (tokens, idx, options, env, renderer) => {
  const alt = renderer.renderInlineAsText(tokens[idx].children, options, env)
  return markdown.utils.escapeHtml(alt ? `图片：${alt}` : '图片')
}

markdown.renderer.rules.table_open = () =>
  '<div class="chat-markdown-table" role="region" aria-label="消息表格" tabindex="0"><table>\n'
markdown.renderer.rules.table_close = () => '</table></div>\n'

export function renderChatMarkdown(content) {
  return markdown.render(content ?? '')
}
