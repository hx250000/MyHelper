# MyHelper 前端

使用 Vue 3、Vue Router 和 Vite。需要 Node.js `^22.18.0 || >=24.12.0`。在本目录运行：

```sh
npm install
npm run dev
```

打开 Vite 输出的地址。开发服务器将 `/api` 代理到 `http://localhost:8080`，因此须先[启动后端](../../README.md#本地启动)；目前没有离线演示。代理目标在 [vite.config.js](vite.config.js) 配置。

## 使用方式

1. 从登录页点击「注册账号」进入 `/register`，填写用户名、密码并确认密码。注册成功后返回登录页，并预填用户名。也可直接调用[后端注册接口](../../backend/MyHelper/docs/api.md#用户注册)。
2. 在 `/login` 输入注册时的用户名和密码。校验成功后，页面只在浏览器 `localStorage` 保存后端返回的 `userId`（`myhelper.passwordLoginUserId`），不保存密码。旧版仅凭用户 ID 进入过聊天的用户需要重新登录。
3. 聊天页 `/chat` 默认打开空白对话，点击侧栏中的历史会话可加载其消息。点击「新对话」也会返回空白对话，首次发送时才在后端创建会话。可以通过输入框的附件按钮选择文件，文件会立即上传并在发送时通过 `fileIds` 关联到消息。Enter 发送，Shift+Enter 换行；回复同步返回。若请求失败，页面会尝试刷新历史，请确认问题是否已保存再重发。
4. 消息支持 Markdown 渲染。助手回复若有知识库来源，可展开「参考文档」查看文件名；目前不能从文件名跳到原文。若首轮回复已提交后台标题任务，页面会轮询会话列表，最长约两分钟。
5. 在「历史会话」中点击某条会话旁的「⋯」，或右键该条目，可选择「重命名」或「删除」。新名称去掉首尾空白后不能为空、最多 255 个字符。删除需要确认；删除当前会话后回到空白对话，删除其他会话不影响当前对话。删除只隐藏会话，不清除已保存的历史消息，目前没有恢复入口。
6. 从聊天侧栏点击「知识库管理」进入 `/knowledge`。「全局搜索」同时查询公共库和自己的个人库，按相关性显示片段、来源库和文件名。「添加文档」支持最大 4 MB 的非空 `.md` 文件；点击文件名可预览索引片段，也可逐条删除文档的全部索引切片。同名替换和删除都需要确认。页面不管理公共库，也不展示完整原文；后端需按[知识库配置](../../backend/MyHelper/docs/api.md#qdrant-知识库)开启管理接口。

「退出登录」只清除本机浏览器保存的用户 ID，不会删除账户、会话或消息。

### 代码位置

- `src/views/ChatView.vue`：聊天、历史消息、会话管理、标题轮询和参考文档展示。
- `src/components/ChatMarkdown.vue`、`src/chatMarkdown.js`：消息的 Markdown 渲染。
- `src/views/KnowledgeView.vue`：知识库全局搜索，以及个人知识库的文档列表、上传与删除。
- `src/views/KnowledgePreviewView.vue`：所选文档的只读索引预览。
- `src/views/LoginView.vue`、`src/views/RegisterView.vue`：用户名和密码登录与注册；`src/router/index.js` 根据本地登录状态决定是否跳转。
- `src/chatApi.js`：同源 `/api` 请求与统一响应解析；`src/userSession.js`：本地 ID 读写。

## 测试与构建

```sh
npm test
npm run build
npm run preview
```

单测覆盖登录和注册接口、注册表单校验、旧登录记录失效、Markdown 渲染和参考文件名处理；会话菜单、删除确认等交互需在浏览器中联调。

产物在 `dist/`。部署静态文件时由站点或反向代理将 `/api` 转给后端，并为 Vue Router 的历史模式配置 `index.html` 回退；开发代理不能替代部署配置。登录接口仅校验用户名和密码，不签发会话凭据，聊天和知识库接口也没有身份鉴权，不应直接暴露给不可信网络。
