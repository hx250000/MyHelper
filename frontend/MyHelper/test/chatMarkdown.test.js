import assert from 'node:assert/strict'
import { test } from 'node:test'
import { renderChatMarkdown } from '../src/chatMarkdown.js'

test('renders Markdown blocks and preserves chat line breaks', () => {
  const html = renderChatMarkdown(
    '# 标题\n\n第一行\n第二行\n\n- **粗体**\n- *斜体*\n\n> `代码`\n\n```js\nif (a < b) {}\n```',
  )

  assert.match(html, /<h1>标题<\/h1>/)
  assert.match(html, /<p>第一行<br>\n第二行<\/p>/)
  assert.match(html, /<ul>\n<li><strong>粗体<\/strong><\/li>\n<li><em>斜体<\/em><\/li>/)
  assert.match(html, /<blockquote>\n<p><code>代码<\/code><\/p>/)
  assert.match(html, /<pre><code class="language-js">if \(a &lt; b\) \{\}/)
})

test('renders a scrollable table and protects the original tab when opening links', () => {
  const html = renderChatMarkdown('| 名称 |\n| --- |\n| [文档](https://example.com/docs) |')

  assert.match(html, /<div class="chat-markdown-table" [^>]+><table>/)
  assert.match(html, /<th>名称<\/th>/)
  assert.match(
    html,
    /<td><a href="https:\/\/example\.com\/docs" target="_blank" rel="noopener noreferrer">文档<\/a><\/td>/,
  )
  assert.match(html, /<\/table><\/div>/)
})

test('escapes raw HTML and does not create unsafe links or load images', () => {
  const html = renderChatMarkdown(
    '<b>原始标签</b>\n\n[链接](javascript:invalid)\n\n![<封面>](https://example.com/cover.png)',
  )

  assert.match(html, /&lt;b&gt;原始标签&lt;\/b&gt;/)
  assert.match(html, /图片：&lt;封面&gt;/)
  assert.doesNotMatch(html, /<b>|href="javascript:|<img\b|https:\/\/example\.com\/cover\.png/)
})
