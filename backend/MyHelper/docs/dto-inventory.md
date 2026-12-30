# 后端跨类 DTO 清单

按 [生产源码](../src/main/java/com/inshot/hx/myhelper) 中的参数、返回值和组合字段核对，包含通过 `var` 接收或随集合传递的对象。箭头表示数据流向。测试只用于核对引用。

共 **27 个跨类 DTO**，其中 3 个是嵌套 `record`，24 个是顶层类型（含通用响应）。另列 1 个 JPA 查询投影、4 个只在 Controller 解包的请求和 2 个未找到调用方的请求。实体、枚举、框架类型和类内中间结果不计入 DTO 总数。

## 1. 嵌套类型

### 历史检索参数

| 定义 | 可见性 | 数据流向 | 携带的数据 |
| --- | --- | --- | --- |
| [`HistoryEmbeddingCache.Turn`](../src/main/java/com/inshot/hx/myhelper/chat/service/HistoryEmbeddingCache.java#L178) | 包内 | `ConversationHistorySearchService.search` → `HistoryEmbeddingCache.embed`，按列表传入 | `assistantMessageId`、`text`（一轮问答） |

### 随外层 DTO 传递的 2 个 record

| 定义 | 所属字段 | 跨类使用方式 |
| --- | --- | --- |
| [`AiResponse.TokenUsage`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/AiResponse.java#L42) | `AiResponse.usage` | `AiService` 也直接调用 `TokenUsage.from`。正式聊天中 `ChatService` 读取 `completionTokens`，无历史接口通过 `AiResponse` 返回三项用量。 |
| [`DebugSnapshot.Entry`](../src/main/java/com/inshot/hx/myhelper/dto/response/DebugSnapshot.java#L10) | `DebugSnapshot.vectorStore` 的 Map 值 | `InternalKnowledgeService` 构造含 `id`、`text`、`metadata` 的条目，随快照交给 `KnowledgeDebugExportService` 导出并返回给 `KnowledgeController`。 |

### 仓库查询投影

[`KnowledgeChunkRepository.ReadableChunk`](../src/main/java/com/inshot/hx/myhelper/repository/KnowledgeChunkRepository.java#L29) 是 Spring Data 的投影接口。查询结果从 `KnowledgeChunkRepository.findReadableChunks` 经 `KnowledgeStorageService.findReadableChunks` 传给 `PersistentKnowledgeService.search`，提供切片 ID、文档 ID、文件名、章节、正文和向量。

`ParsedMarkdown` 的跨类使用、`IndexedChunk` 和 `ReadableChunk` 都涉及 MySQL 知识库服务。[KnowledgeController](../src/main/java/com/inshot/hx/myhelper/controller/KnowledgeController.java) 中对应的 MySQL 路由已注释，当前上传和检索接口调用 `InternalKnowledgeService`。

## 2. 已独立定义的 24 个跨类 DTO

### 聊天和知识库服务的参数与返回值（5 个）

| 定义 | 数据流向 | 携带的数据 |
| --- | --- | --- |
| [`SendMessageCommand`](../src/main/java/com/inshot/hx/myhelper/chat/service/dto/SendMessageCommand.java) | `ChatController.send` → `ChatService.sendMessage` | `userId` 来自认证上下文，`conversationId`、`content`、`fileIds` 来自请求体 |
| [`ChatContext`](../src/main/java/com/inshot/hx/myhelper/chat/service/dto/ChatContext.java) | `ChatContextService.prepare` → `ChatService.processMessage` → `AiService.chat` | `dialogueHistory`、`knowledge`、`historyReferences` |
| [`HistorySelection`](../src/main/java/com/inshot/hx/myhelper/chat/service/dto/HistorySelection.java) | `ChatContextBudget.fitHistory` → `AiService.chat` | `messages`（Spring AI 消息）、`estimatedTokens` |
| [`ParsedMarkdown`](../src/main/java/com/inshot/hx/myhelper/dto/knowledge/ParsedMarkdown.java) | `InternalKnowledgeService.parseMarkdown` → `PersistentKnowledgeService.indexMarkdown` | `filename`、`original`、`chunks` |
| [`IndexedChunk`](../src/main/java/com/inshot/hx/myhelper/dto/knowledge/IndexedChunk.java) | `PersistentKnowledgeService.indexMarkdown` → `KnowledgeStorageService.replaceDocument`，按列表传入 | `number`、`title`、`text`、`embedding`（字节数组） |

### 聊天、消息和会话（9 个）

| 类型 | 数据流向 |
| --- | --- |
| [`ChatResult`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/ChatResult.java) | `AiService.chat` → `ChatService.processMessage`，包含 `response`、`references` 和本轮文件工具登记的 `generatedFileIds`。后端将文件 ID 传给 `MessageService.saveAssistantMessage`，前端通过 `assistantMessage.attachments` 获取附件。 |
| [`AiResponse`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/AiResponse.java) | `AiService.chatWithoutHistory` → `AiController`，正式聊天中随 `ChatResult` 传给 `ChatService`。 |
| [`KnowledgeReference`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/KnowledgeReference.java) | `AiService` → `ChatResult.references` → `ChatService` → `SendMessageResponse.references`。保存消息时只传去重后的来源名。 |
| [`MessageAttachment`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/MessageAttachment.java) | `MessageAttachmentService` → `MessageResponse.attachments`，按消息返回有序的附件元数据。 |
| [`MessageResponse`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/MessageResponse.java) | `MessageService` → `MessageController`、`ChatService`、`ChatContextService`。消息还传给历史检索、模型和标题服务，并组成发送响应。 |
| [`SendMessageResponse`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/SendMessageResponse.java) | `ChatService.sendMessage` → `ChatController.send`，含本轮两条消息、引用和标题状态。 |
| [`ConversationResponse`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/ConversationResponse.java) | `ConversationService.createConversation` → `ConversationController`，也作为会话列表元素。 |
| [`ConversationListResponse`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/ConversationListResponse.java) | `ConversationService.getMyConversation` → `ConversationController.getMyConversation`。 |
| [`DeleteConversationResponse`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/DeleteConversationResponse.java) | `ConversationService.deleteConversation` → `ConversationController.deleteConversation`。 |

### 用户、知识库和通用响应（10 个）

| 类型 | 数据流向 |
| --- | --- |
| [`RegisterRequest`](../src/main/java/com/inshot/hx/myhelper/dto/request/RegisterRequest.java) | `UserController.register` → `UserService.register`，整对象传入。 |
| [`RegisterResponse`](../src/main/java/com/inshot/hx/myhelper/dto/response/RegisterResponse.java) | `UserService.register` → `UserController.register`。 |
| [`LoginRequest`](../src/main/java/com/inshot/hx/myhelper/dto/request/LoginRequest.java) | `UserController.login` → `UserService.login`，整对象传入。 |
| [`LoginResponse`](../src/main/java/com/inshot/hx/myhelper/dto/response/LoginResponse.java) | `UserService.login` → `UserController.login`，其中 `userId` 用于建立会话。 |
| [`CurrentUserResponse`](../src/main/java/com/inshot/hx/myhelper/dto/response/CurrentUserResponse.java) | `UserService.getCurrentUser` → `UserController.me`。 |
| [`KnowledgeIndexResult`](../src/main/java/com/inshot/hx/myhelper/dto/response/KnowledgeIndexResult.java) | `InternalKnowledgeService` → `KnowledgeController` 的上传接口。MySQL 路径中由 `KnowledgeStorageService.replaceDocument` 返回给 `PersistentKnowledgeService.indexMarkdown`。 |
| [`KnowledgeDocumentSummary`](../src/main/java/com/inshot/hx/myhelper/dto/response/KnowledgeDocumentSummary.java) | `InternalKnowledgeService` → `KnowledgeController`，公共和个人文档列表元素。 |
| [`KnowledgeIndexChunk`](../src/main/java/com/inshot/hx/myhelper/dto/response/KnowledgeIndexChunk.java) | `InternalKnowledgeService` → `KnowledgeController`，公共和个人文档预览元素。 |
| [`DebugSnapshot`](../src/main/java/com/inshot/hx/myhelper/dto/response/DebugSnapshot.java) | `InternalKnowledgeService.getAllDocuments` → `KnowledgeDebugExportService.export` → `KnowledgeController.debug`。 |
| [`ApiResponse<T>`](../src/main/java/com/inshot/hx/myhelper/common/api/ApiResponse.java) | 各 Controller 和 `GlobalExceptionHandler` 使用的泛型响应。调试导出服务直接返回 `ApiResponse<DebugSnapshot>`。 |

## 3. 其余 6 个顶层请求

| 类型 | 使用现状 |
| --- | --- |
| [`AiRequest`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/AiRequest.java) | `AiController.chat` 只把 `message` 传给 `AiService.chatWithoutHistory`。 |
| [`SendMessageRequest`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/SendMessageRequest.java) | `ChatController.send` 取出会话 ID、内容和附件 ID 列表，结合当前用户 ID 构造 `SendMessageCommand`。 |
| [`RenameConversationRequest`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/RenameConversationRequest.java) | `ConversationController.renameConversation` 取出会话 ID 和新名称，连同用户 ID 传给 `ConversationTitleService.renameTitleManually`。 |
| [`DeleteConversationRequest`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/DeleteConversationRequest.java) | `ConversationController.deleteConversation` 校验会话 ID 后，连同用户 ID 传给 `ConversationService.deleteConversation`。 |
| [`SaveMessageRequest`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/SaveMessageRequest.java) | 仅见 `MessageService.saveUserMessage(SaveMessageRequest)` 兼容重载，未找到调用方。正式聊天调用三个参数的重载。 |
| [`SaveAssistantMessageRequest`](../src/main/java/com/inshot/hx/myhelper/chat/api/dto/SaveAssistantMessageRequest.java) | 生产和测试源码中均未找到外部引用。`ChatService` 调用的 `saveAssistantMessage` 还传入 `replyToMessageId` 和 `referenceSources`，该请求缺少这两个字段。 |

## 4. 仅在所属类内部使用的 11 个 private record

| 所属类 | 类型 |
| --- | --- |
| `AiService` | `ModelFailure`、`PromptSection`、`CurrentMessage`、`PromptEstimates` |
| `ChatContextService` | `HistorySearchResult` |
| `ConversationHistorySearchService` | `HistoryRound`、`ScoredRound` |
| `HistoryEmbeddingCache` | `Slot` |
| `InternalKnowledgeService` | `IndexedDocument` |
| `MarkdownChunker` | `Heading` |
| `PersistentKnowledgeService` | `RankedChunk` |

## 5. 直接返回实体或框架对象的接口

- [UserController.getAllUser](../src/main/java/com/inshot/hx/myhelper/controller/UserController.java#L121) 直接返回 `ApiResponse<List<User>>`。[User](../src/main/java/com/inshot/hx/myhelper/entity/User.java) 含 `passwordHash` 且类上有 Lombok `@Getter`，存在序列化敏感字段的风险。建议优先核查该接口的实际响应和访问权限。
- `KnowledgeController` 的公共、个人和全局搜索均直接返回 Spring AI 的 `List<Document>`。聊天上下文和历史检索也使用该类型。
