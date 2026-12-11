# MyHelper 前端

使用 Vue 3、Vue Router 和 Vite。需要 Node.js `^22.18.0 || >=24.12.0`。在本目录运行：

```sh
npm install
npm run dev
```

打开 Vite 输出的地址。开发服务器将 `/api` 代理到 `http://localhost:8080`，因此须先[启动后端](../../README.md#本地启动)；目前没有离线演示。代理目标在 [vite.config.js](vite.config.js) 配置。

## 使用方式

1. 调用[后端注册接口](../../backend/MyHelper/docs/api.md#用户注册)，取得响应中的 `data.id`。目前没有前端注册表单。
2. 在 `/login` 输入已有用户 ID。页面用会话列表接口确认 ID 存在并保存到浏览器 `localStorage`（`myhelper.userId`）。密码输入框未启用，没有后端登录、会话凭据或鉴权。
3. 聊天页 `/chat` 显示历史会话和消息，访问 `/` 会重定向到聊天页。点击「新对话」只切换到新对话界面，首次发送时才调用创建接口，然后同步发送消息。回复成功后页面显示本轮问答；请求失败时会尝试刷新历史，请确认问题是否已保存再决定重发。
4. 若回复通知后台标题已入队，页面会轮询会话列表，最长约两分钟。退出只清除本机浏览器的用户 ID，不会删除账户、会话或消息。
5. 从聊天侧栏点击「知识库管理」进入 `/knowledge`。点击「全局搜索」输入关键词或问题，同时查询公共库和自己的个人库；结果按相关性显示片段、来源库和文件名。点击「添加文档」可在弹窗上传最大 4 MB 的非空 `.md` 文件；也可以点击文件名预览索引片段，或逐条删除文档的全部索引切片。上传已有的同名文件、删除文档都需要先确认；上传成功后弹窗会自动关闭，操作成功后列表会刷新。页面不管理公共库，也不展示完整原文。后端需按[知识库配置](../../backend/MyHelper/docs/api.md#qdrant-知识库)开启管理接口。

### 代码位置

- `src/views/ChatView.vue`：聊天、会话列表、历史消息、标题轮询。
- `src/views/KnowledgeView.vue`：知识库全局搜索，以及个人知识库的文档列表、上传与删除。
- `src/views/KnowledgePreviewView.vue`：所选文档的只读索引预览。
- `src/views/LoginView.vue`：用户 ID 联调入口；`src/router/index.js` 根据本地 ID 决定是否跳转。
- `src/chatApi.js`：同源 `/api` 请求与统一响应解析；`src/userSession.js`：本地 ID 读写。

## 构建

```sh
npm run build
npm run preview
```

产物在 `dist/`。部署静态文件时由站点或反向代理将 `/api` 转给后端，并为 Vue Router 的历史模式配置 `index.html` 回退；开发代理不能替代部署配置。因为后端尚无鉴权，不应把联调页面和 API 直接暴露给不可信网络。
