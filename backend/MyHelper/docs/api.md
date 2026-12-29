# MyHelper API

本地地址默认为 `http://localhost:8080`。普通 JSON 响应采用 `{code, message, data}`，详见[统一返回格式](api-response.md)。以下列出当前已注册的业务接口。

**仅用于可信开发环境。** 会话、消息历史、正式聊天和个人知识库接口（含全局搜索）使用服务端 Session 鉴权；公共知识库读写、调试等接口还未接入。当前没有流式回复 API。

## 用户注册

`POST /api/users/register`，请求为 `application/json`。

```sh
curl -i http://localhost:8080/api/users/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"xiaoming","password":"example-pass123"}'
```

成功返回 HTTP 201，`data` 包含 `id`、`username`、`createdAt`、`updatedAt`；不包含密码、哈希或 Token。`data.id` 为服务端生成的 16 位 URL 安全字符串，后续作为 `userId`。

用户名去掉首尾空白后须为 1～64 个 Java 字符（UTF-16 长度）；密码至少 8 个 Unicode 码点且最多 72 个 UTF-8 字节，不能全为空白，不剥离首尾空格。密码使用 BCrypt（cost 12）保存。重复用户名返回 HTTP 409；大小写等同名规则取决于 MySQL 列排序规则。

## 用户登录

`POST /api/users/login`，请求为 `application/json`，包含 `username` 和 `password`。校验成功返回 HTTP 200，`data` 包含 `userId` 和 `username`；用户名或密码错误时返回 HTTP 401（`40100`）。

成功响应通过 `Set-Cookie` 设置 `JSESSIONID`（`HttpOnly`、`SameSite=Lax`），Session ID 不出现在 JSON 中。服务端 Session 只存登录用户 ID，默认空闲超时 30 分钟；重新登录会作废当前浏览器带来的旧 Session。登录失败不创建新 Session。HTTPS 环境可设置 `SERVER_SERVLET_SESSION_COOKIE_SECURE=true` 强制 Cookie 只走 HTTPS。

## 当前登录用户

`GET /api/users/me`，不需要参数或请求体。服务端只根据 `JSESSIONID` 对应的 Session 识别用户。成功返回 HTTP 200，`data` 仅包含 `userId` 和 `username`；没有有效 Session 或对应账号已不存在时返回 HTTP 401（`40100`），不会创建新 Session。响应不缓存（`Cache-Control: no-store`）。

## 退出登录

`POST /api/users/logout`，不需要请求体。浏览器在同源请求中自动带上 Session Cookie。服务端销毁当前 Session，并通过 `Set-Cookie` 使 `JSESSIONID` 立即过期。成功返回 HTTP 200，`data` 为 `null`；没有有效 Session 或重复退出也返回成功，不会创建新 Session。

前端退出按钮会等接口确认成功后再清除本地 `userId` 并返回登录页；退出失败时保留当前页面并提示重试。

## 会话与消息

下表前六个接口只从 Session 识别用户，不读取客户端传入的 `userId`。没有有效 Session 返回 `401`；已登录但不是会话所有者返回 `403`。四个写接口需要 `X-Requested-With: XMLHttpRequest`，同时拒绝浏览器标记为非同源的请求。请保持同源部署，不要为这些路由开放跨源凭据和此请求头。`/api/ai/chat/nomemory` 不在本批鉴权范围内。

| 方法与路径 | 请求 | 成功响应中的 `data` |
| --- | --- | --- |
| `POST /api/conversation/new` | 无需请求体 | HTTP 201；会话对象 |
| `POST /api/conversation/rename` | JSON：`conversationId`、`newName` | 去除首尾空白后的标题字符串 |
| `POST /api/conversation/delete` | JSON：`conversationId` | `{conversationId, userId, title, modelName}` |
| `GET /api/conversation/my` | 无需参数 | `{username, conversations}` |
| `GET /api/messages/history` | 查询参数：`conversationId` | 消息数组，按会话内 `sequence` 递增 |
| `POST /api/chat/send` | JSON：`conversationId`、`content`、可选 `fileIds` | `{userMessage, assistantMessage, references, conversationTitle, conversationTitlePending}` |
| `POST /api/ai/chat/nomemory` | JSON：`message` | `{reply, id, model, finishReason, usage}`；不查会话、不保存消息 |

会话对象包含 `id`、`userId`、`title`、`modelName`、`createdAt`、`updatedAt`。新会话归登录用户所有，初始标题为「新对话」，`modelName` 为 `null`，实际聊天模型来自后端配置。会话列表接口未显式排序，前端按 `id` 降序展示。

手动改名时，`newName` 去掉首尾空白后须为 1～255 个 Unicode 字符，否则返回 HTTP 400。会话不存在或已删除时返回 HTTP 404；登录用户不是会话所有者时返回 HTTP 403，不修改标题。后台自动标题只会写入仍使用默认标题、且尚未删除的会话。

删除会话仅设置软删除标记，不移除历史消息；所有者重复删除已删除的会话仍返回 HTTP 200。目前没有恢复接口。会话列表不返回已删除项；所有者对已删除会话读取历史或发送消息时返回 HTTP 404。

删除请求应使用正整数 `conversationId`，缺少或不合法时返回 HTTP 400。会话不存在返回 404（`40400`），归属不匹配返回 403（`40300`），正在处理消息返回 409（`40900`），可等本轮结束后重试。

消息对象包含 `id`、`conversationId`、`role`、`content`、`sequence`、`status`、`modelName`、`tokenCount`、`createdAt`、`updatedAt`、`referenceSources`、`attachments`。时间字段是服务端 `LocalDateTime`，不包含时区。

发送时可以用 `fileIds` 为本条用户消息绑定已有文件，数组顺序决定展示顺序。示例中的 UUID 需替换为该会话已有的 `stored_file.file_id`。

```json
{
  "conversationId": 1,
  "content": "保存这份报告供后续讨论",
  "fileIds": ["0eebb905-0425-4b66-af85-154a4725d74b"]
}
```

省略 `fileIds` 或传空数组时沿用纯文本流程。消息正文仍须非空。文件 ID 重复、元素为空、文件不存在、归属不符、未就绪或已过期均返回 HTTP 400，不保存本条消息，也不调用模型。

发送结果和历史中的每条消息均包含 `attachments` 数组，每项含 `fileId`、`originalName`、`mimeType`、`fileSize`（字节）、`relationType`（用户输入 `INPUT` 或助手输出 `OUTPUT`）和 `sortOrder`（从 1 开始）。无附件时返回 `[]`，历史中隐藏过期或已不可用的文件。当前只保存关联并返回元数据，未提供聊天文件上传、下载或模型读取文件的功能。

发送结果和历史消息均返回 `referenceSources`，如 `["README.md", "guide.md"]`。这是随助手回复保存的文件名列表，只包含实际纳入本轮模型输入的知识库文件，按文件名去重并保留首次出现的顺序；公库和个人库的同名文件也合并。它不包含片段、切片 ID 或链接。用户消息、无来源的回复及功能上线前的旧回复均返回空数组。

发送结果原有的顶层 `references` 保持不变，每项为 `{source, sectionTitle}`；无引用时是空数组。兼容字段 `conversationTitle` 当前为 `null`；`conversationTitlePending=true` 表示标题已提交到后台，不保证生成成功。读取新标题使用会话列表。

```sh
# 用本地测试账号登录，将 Cookie 保存到临时文件（不要共享或提交）。
cookie_jar=$(mktemp)
curl -sS -c "$cookie_jar" http://localhost:8080/api/users/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"xiaoming","password":"example-pass123"}'

curl -i -b "$cookie_jar" http://localhost:8080/api/conversation/my
curl -i -b "$cookie_jar" -X POST http://localhost:8080/api/conversation/new \
  -H 'X-Requested-With: XMLHttpRequest'

# 将 conversationId 换为创建会话响应中的 data.id。
curl -i -b "$cookie_jar" http://localhost:8080/api/chat/send \
  -H 'X-Requested-With: XMLHttpRequest' \
  -H 'Content-Type: application/json' \
  -d '{"conversationId":1,"content":"你好，请介绍一下你自己"}'

curl -i -b "$cookie_jar" 'http://localhost:8080/api/messages/history?conversationId=1'

curl -i -b "$cookie_jar" http://localhost:8080/api/conversation/rename \
  -H 'X-Requested-With: XMLHttpRequest' \
  -H 'Content-Type: application/json' \
  -d '{"conversationId":1,"newName":"联调会话"}'

# 只对无需保留在列表中的测试会话执行软删除。
curl -i -b "$cookie_jar" http://localhost:8080/api/conversation/delete \
  -H 'X-Requested-With: XMLHttpRequest' \
  -H 'Content-Type: application/json' \
  -d '{"conversationId":1}'

# 用完退出，之后可清理临时 Cookie 文件。
curl -i -b "$cookie_jar" -c "$cookie_jar" -X POST http://localhost:8080/api/users/logout
```

聊天是同步请求。同一会话已有请求处理中时返回 HTTP 409；归属不匹配为 403；消息已保存后上游模型失败通常返回 502，历史中可能已存在本轮问题，重试前先查询。无会话调试接口也受问题长度与输入预算限制；`usage` 若存在，含 `promptTokens`、`completionTokens`、`totalTokens`。完整行为见[模型上下文与发送链路](model-message-history.md)。

## Qdrant 知识库

在后端 `.env` 中启用 `KNOWLEDGE_ENABLED=true`，设置 `AI_EMBEDDING_PROVIDER=openai` 以及 embedding 的 `AI_EMBEDDING_API_KEY`、`AI_EMBEDDING_BASE_URL`、`AI_EMBEDDING_MODEL`；设置 `VECTORSTORE_HOST`、`VECTORSTORE_PORT`（本地 Qdrant 的 gRPC 端口通常为 `6334`）和 `VECTORSTORE_COLLECTION_NAME`。当前 Qdrant 配置不使用 TLS。启用知识库后，聊天会尝试检索，**不需要**开启管理接口。只想用历史问答语义检索时，可以启用 embedding 而保持知识库关闭。

下面整个 `/api/knowledge` 控制器（含查询和删除）要求同时开启 `KNOWLEDGE_ENABLED=true`、`KNOWLEDGE_UPLOAD_ENABLED=true`：

个人库接口和全局搜索只从 Session 获取用户身份，不读取客户端传入的 `userId`。没有有效 Session 返回 `401`，响应不缓存。个人上传、删除还需要 `X-Requested-With: XMLHttpRequest`，浏览器标记为非同源或缺少此头时返回 `403`。公共库原有读写接口保持不变。

| 方法 | 公共库 | 个人库 | 参数 |
| --- | --- | --- | --- |
| POST | `/api/knowledge/public/documents` | `/api/knowledge/my/documents` | `multipart/form-data` 的 `file` |
| GET | `/api/knowledge/public/documents` | `/api/knowledge/my/documents` | 无需参数 |
| GET | `/api/knowledge/public/documents/preview` | `/api/knowledge/my/documents/preview` | `filename`（列表返回的完整文件名） |
| GET | `/api/knowledge/search/public` | `/api/knowledge/search/my` | `query` |
| DELETE | `/api/knowledge/public/delete` | `/api/knowledge/my/delete` | `filename` |

上传支持非空的 `.md` 文件（单文件最多 4 MB，请求最大 10 MB）。在相同知识库范围内再次上传同名文件会替换索引；上传成功返回 `source` 和 `chunkCount`。列表返回按文件名排序的 `{filename, chunkCount, ownerId}` 数组；公库的 `ownerId` 是 `public`，空库返回 `[]`。搜索返回匹配的 Spring AI 文档对象。

上传时按 Markdown 的 `#` 至 `######` 标题划分章节，首个标题前的非空前言独立处理。父章节正文只索引一次，没有正文的父标题随子章节保留。反引号或波浪号围栏代码块中的标题示例不会触发分节。

每片连同标题最多 768 个 token，按 Spring AI 默认的 `CL100K_BASE` 估算。超长章节、前言和无标题文档会优先沿换行切分，必要时在行内按 Unicode 码点切分。子片会重复所属标题路径。如果需要切分且标题路径本身超过 384 个 token，标题会随正文一起切分，只保留一次。

有标题的切片在搜索结果中带有 `metadata.heading_path`（如 `网络 > DNS > 缓存`）和 `metadata.section_title`（如 `缓存`）。聊天引用的 `sectionTitle` 取最深一级标题，无标题时为 `null`。已有索引保持原样，重新上传同名文档后才应用新规则。

`GET /api/knowledge/search/global` 只需传非空的 `query`。它只搜索公共库（`public/public`）和登录用户的私有库（`private/<userId>`），按相似度统一排名，以 0.6 为匹配阈值，合计最多返回 5 个切片，无匹配时返回 `[]`。结果可通过 `metadata.knowledge_type` 区分公库与私库。登录后缺少 `query` 或内容为空白时返回 `400`。

文档删除同时匹配 Qdrant 元数据 `source`（完整文件名，区分大小写）、`knowledge_type` 和 `owner_id`：个人库使用 `private` 和从 Session 取得的用户 ID，公共库使用 `public` 和固定的 `public`。接口直接按过滤条件删除全部匹配切片，不会删除整个库、本地原文件或其他范围的同名文档。没有匹配时仍返回传入的文件名。

后端日志可按 `knowledge_document_upload` 和 `knowledge_document_delete` 筛选。日志包含库类型、归属 ID、文件名，异常时会标明失败阶段。上传日志区分新增和同名替换，并记录切片数。索引写入失败时还会记录底层异常类型 `rootCauseType` 和最长切片的 UTF-16 长度 `maxChunkChars`。删除日志只记录请求成功或失败，不区分没有匹配和已删除，也不记录删除数量。操作日志不记录文档正文或向量。

个人索引预览按私有库、登录用户和 `filename` 精确筛选，返回 `{id, chunkIndex, text}` 数组。`chunkIndex` 从 0 开始，未记录顺序的旧片段以 `null` 返回并排在最后。当前用户没有匹配的索引时返回 `404`。预览只返回实际索引的文本，不返回完整上传原文或向量。

```sh
curl -i http://localhost:8080/api/knowledge/public/documents \
  -F 'file=@notes.md'

# cookie_jar 是登录时用 curl -c 保存的有效 Cookie 文件。
curl -i -b "$cookie_jar" http://localhost:8080/api/knowledge/my/documents
curl -i -b "$cookie_jar" http://localhost:8080/api/knowledge/my/documents \
  -H 'X-Requested-With: XMLHttpRequest' -F 'file=@notes.md'
curl -iG -b "$cookie_jar" http://localhost:8080/api/knowledge/search/global \
  --data-urlencode 'query=怎么配置？'
```

`GET /api/knowledge/debug` 还要求 `KNOWLEDGE_DEBUG_ENABLED=true`（控制器启用但调试关闭时返回 404）。它返回并覆盖保存整个 collection 的正文和元数据（不含向量），默认文件为后端的 `docs/addition/vectorStoreOutput.md`，可用 `KNOWLEDGE_DEBUG_OUTPUT_PATH` 指定。快照可能含个人文档正文，应保持调试关闭，除非在受控环境排查。

上述接口及聊天检索使用 Qdrant。`PersistentKnowledgeService` 保留在代码里，其 MySQL 文档存储未接入生效的 API 或聊天链路。
