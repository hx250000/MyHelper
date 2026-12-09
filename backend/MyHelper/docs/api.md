# MyHelper API

本地地址默认为 `http://localhost:8080`。普通 JSON 响应采用 `{code, message, data}`，详见[统一返回格式](api-response.md)。以下列出当前已注册的业务接口。

**仅用于可信开发环境。** 后端尚不验证用户身份；调用方提交的 `userId` 只是数据归属参数。当前没有登录、退出、会话删除或流式回复 API。前端「退出」只清除浏览器本地记录。

## 用户注册

`POST /api/users/register`，请求为 `application/json`。

```sh
curl -i http://localhost:8080/api/users/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"xiaoming","password":"example-pass123"}'
```

成功返回 HTTP 201，`data` 包含 `id`、`username`、`createdAt`、`updatedAt`；不包含密码、哈希或 Token。`data.id` 为服务端生成的 16 位 URL 安全字符串，后续作为 `userId`。

用户名去掉首尾空白后须为 1～64 个 Java 字符（UTF-16 长度）；密码至少 8 个 Unicode 码点且最多 72 个 UTF-8 字节，不能全为空白，不剥离首尾空格。密码使用 BCrypt（cost 12）保存。重复用户名返回 HTTP 409；大小写等同名规则取决于 MySQL 列排序规则。

## 会话与消息

| 方法与路径 | 请求 | 成功响应中的 `data` |
| --- | --- | --- |
| `POST /api/conversation/new` | JSON：`userId` | HTTP 201；会话对象 |
| `GET /api/conversation/my` | 查询参数：`userId` | `{username, conversations}` |
| `GET /api/messages/history` | 查询参数：`userId`、`conversationId` | 消息数组，按会话内 `sequence` 递增 |
| `POST /api/chat/send` | JSON：`userId`、`conversationId`、`content` | `{userMessage, assistantMessage, references, conversationTitle, conversationTitlePending}` |
| `POST /api/ai/chat/nomemory` | JSON：`message` | `{reply, id, model, finishReason, usage}`；不查会话、不保存消息 |

会话对象包含 `id`、`userId`、`title`、`modelName`、`createdAt`、`updatedAt`。创建时只使用 `userId`；请求 DTO 虽有 `title`、`modelName`，当前服务不会应用它们。初始标题为「新对话」，`modelName` 为 `null`，实际聊天模型来自后端配置。会话列表接口未显式排序，前端按 `id` 降序展示。

消息对象包含 `id`、`conversationId`、`role`、`content`、`sequence`、`status`、`modelName`、`tokenCount`、`createdAt`、`updatedAt`。时间字段是服务端 `LocalDateTime`，不包含时区。发送成功时，`references` 只包含实际纳入模型输入且有出处的知识片段，每项为 `{source, sectionTitle}`；无引用时是空数组。兼容字段 `conversationTitle` 当前为 `null`；`conversationTitlePending=true` 表示标题已提交到后台，不保证生成成功。读取新标题使用会话列表。

```sh
# 将以下用户 ID 换为注册响应中的 data.id。
curl -i http://localhost:8080/api/conversation/new \
  -H 'Content-Type: application/json' \
  -d '{"userId":"aB3dE5fG7hI9jK1m"}'

# 将 conversationId 换为创建会话响应中的 data.id。
curl -i http://localhost:8080/api/chat/send \
  -H 'Content-Type: application/json' \
  -d '{"userId":"aB3dE5fG7hI9jK1m","conversationId":1,"content":"你好，请介绍一下你自己"}'

curl -i 'http://localhost:8080/api/messages/history?userId=aB3dE5fG7hI9jK1m&conversationId=1'
```

聊天是同步请求。同一会话已有请求处理中时返回 HTTP 409；归属不匹配为 403；消息已保存后上游模型失败通常返回 502，历史中可能已存在本轮问题，重试前先查询。无会话调试接口也受问题长度与输入预算限制；`usage` 若存在，含 `promptTokens`、`completionTokens`、`totalTokens`。完整行为见[模型上下文与发送链路](model-message-history.md)。

## Qdrant 知识库

在后端 `.env` 中启用 `KNOWLEDGE_ENABLED=true`，设置 `AI_EMBEDDING_PROVIDER=openai` 以及 embedding 的 `AI_EMBEDDING_API_KEY`、`AI_EMBEDDING_BASE_URL`、`AI_EMBEDDING_MODEL`；设置 `VECTORSTORE_HOST`、`VECTORSTORE_PORT`（本地 Qdrant 的 gRPC 端口通常为 `6334`）和 `VECTORSTORE_COLLECTION_NAME`。当前 Qdrant 配置不使用 TLS。启用知识库后，聊天会尝试检索，**不需要**开启管理接口。只想用历史问答语义检索时，可以启用 embedding 而保持知识库关闭。

下面整个 `/api/knowledge` 控制器（含查询和删除）要求同时开启 `KNOWLEDGE_ENABLED=true`、`KNOWLEDGE_UPLOAD_ENABLED=true`：

| 方法 | 公共库 | 个人库 | 参数 |
| --- | --- | --- | --- |
| POST | `/api/knowledge/public/documents` | `/api/knowledge/my/documents` | `multipart/form-data` 的 `file`；个人库另传 `userId` |
| GET | `/api/knowledge/public/documents` | `/api/knowledge/my/documents` | 个人库传 `userId` |
| GET | `/api/knowledge/public/search` | `/api/knowledge/my/search` | `query`；个人库另传 `userId` |
| DELETE | `/api/knowledge/public/delete` | `/api/knowledge/my/delete` | `filename`；个人库另传 `userId` |

上传支持非空的 `.md` 文件（单文件最多 4 MB，请求最大 10 MB）。在相同知识库范围内再次上传同名文件会替换索引；上传成功返回 `source` 和 `chunkCount`。列表返回按文件名排序的 `{filename, chunkCount, ownerId}` 数组；公库的 `ownerId` 是 `public`，空库返回 `[]`。搜索返回匹配的 Spring AI 文档对象；删除返回请求指定的文件名，即使没有匹配的切片。

```sh
curl -i http://localhost:8080/api/knowledge/public/documents \
  -F 'file=@notes.md'

curl -iG http://localhost:8080/api/knowledge/my/search \
  --data-urlencode 'userId=aB3dE5fG7hI9jK1m' \
  --data-urlencode 'query=怎么配置？'
```

`GET /api/knowledge/debug` 还要求 `KNOWLEDGE_DEBUG_ENABLED=true`（控制器启用但调试关闭时返回 404）。它返回并覆盖保存整个 collection 的正文和元数据（不含向量），默认文件为后端的 `docs/addition/vectorStoreOutput.md`，可用 `KNOWLEDGE_DEBUG_OUTPUT_PATH` 指定。快照可能含个人文档正文，应保持调试关闭，除非在受控环境排查。

上述接口及聊天检索使用 Qdrant。`PersistentKnowledgeService` 保留在代码里，其 MySQL 文档存储未接入生效的 API 或聊天链路。
