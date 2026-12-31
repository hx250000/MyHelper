# 发送消息与模型上下文

`MessageService.getModelHistory(userId, conversationId, beforeSequence, maxRounds)`
用于取得同一会话最近的完整问答，与前端展示用的 `getHistoryForUser` 分开。
聊天代码位于[后端 chat 包](../src/main/java/com/inshot/hx/myhelper/chat/)；HTTP 参数与响应字段见 [API 文档](api.md#会话与消息)。

## 发送消息链路

1. 聊天页向 `POST /api/chat/send` 提交 `conversationId`、`content`；会话拦截器先从 Session 取得 `userId` 并校验写请求保护头，再由 `ChatController` 把服务端身份和请求内容传给 `ChatService`。
2. `ChatService` 检查会话 ID，再由 `ConversationService` 校验会话归属并在短事务内原子地将 `conversation.busy` 设为 `true`；同一会话已在生成回复时返回 `409`。问题内容和输入 Token 预算校验通过后，`MessageService` 在另一个短事务中锁定会话行、分配消息序号并保存本轮问题。
3. `ChatContextService` 以问题的序号为独占截止点，读取同会话已完成的问答。普通提问有 embedding 时最多读取 50 轮，最近 1 轮作为对话消息，其余轮次参与语义检索；没有 embedding 时取最近 15 轮作为对话历史候选。知识库开启时，用当前问题分别检索 Qdrant 公共库和该用户的个人库，合并结果后交给 `AiService`，个人片段排在公共片段之前。MySQL 知识库不参与这条聊天链路。
4. `AiService` 把近期问答、语义命中的旧问答、知识片段和当前问题按预算组织成 Prompt，在数据库事务外同步调用模型。旧问答的语义命中是参考资料，不作为新的对话轮次。
5. `MessageService` 在另一个短事务中保存 AI 回复并关联本轮问题。对仍用默认标题的会话，首个完整问答保存后只提交后台标题任务，不等模型生成标题。接口返回两条消息、实际进入 Prompt 的知识出处及 `conversationTitlePending`（是否已入队），旧字段 `conversationTitle` 保留为 `null`。若问题落库后回复生成失败，问题不会回滚；请求正常结束或抛出异常时，`ChatService` 都会在短事务中把 `conversation.busy` 恢复为 `false`。

关闭知识库时不会初始化 Qdrant；配置 embedding 后仍可语义检索历史问答。正式聊天中，公共库和个人库分别降级：一路可降级的检索错误不影响另一路，两路都失败时不附加知识库资料，仍调用聊天模型。历史语义检索出现可降级的错误时，使用最近最多 15 轮完整对话。业务 4xx、取消或中断不会被吞掉。降级只影响当前请求，不改变知识库管理接口或聊天模型的错误行为，也不会把未取得的资料列为引用。

后台标题使用单独的单线程执行器，最多等待 16 个任务。模型只接收首轮问题和回复，生成上限为 256 个输出 token，保存的标题最多 40 个字符。写回时要求会话未删除、标题仍是默认的「新对话」，因此不会覆盖非默认的手动标题。队列满、进程重启或生成失败时保留默认标题，后续轮次不补生成，不影响正文或会话占用。页面收到 `conversationTitlePending=true` 时，最多约两分钟通过会话列表刷新标题；超出窗口才完成的标题会在重新打开页面后显示。

知识库引用中实际纳入模型输入的文件名会去重后随助手回复持久化，发送结果和历史读取都可通过 `referenceSources` 展示。它不是可跳转的片段引用；后续替换或删除文档也不会改写旧回复中记录的文件名。

聊天端点为 DeepSeek 官方 `api.deepseek.com` 时，共享聊天模型为正文、调试聊天和后台标题请求发送 `thinking: {"type": "disabled"}`。切换到其他供应商时不自动发送此 DeepSeek 专用字段；embedding 配置不变。

## 整理当前对话

正式聊天中，`ChatContextService` 按常用表达识别会话整理请求，例如“整理当前对话记录”“我们之前聊了些什么？”和“整理本次对话的历史记录写入 test.txt”。识别后跳过历史语义检索和知识库检索。询问如何导出、总结附件中的对话或明确要求结合知识库时仍按普通提问处理。识别基于规则，未匹配的说法沿用普通聊天逻辑。

`MessageService.getReviewHistory` 沿用会话权限、回复关联和截止序号校验，最多检查最近 100 轮候选问答。按时间提供已完成的问答和可用附件名，不重新上传历史文件。当前整理请求只作为最后一条用户消息发送。直接回复和写入文件使用相同的历史范围。

`ChatContextBudget.fitReview` 优先保留全文。预算不足时，长消息改为带有 `…[节选]…` 标记的首尾片段，尽量覆盖不同话题。仍放不下时只保留能容纳的最近问答。系统提示中写入实际提供的轮数，要求说明节选或未覆盖的记录。原始消息保持不变。

## AiService 内部流程

`AiService` 不负责检索知识库或查询数据库历史；它接收调用方准备好的当前问题、近期对话、知识库文档和语义检索历史文档，然后负责校验、组装模型消息、控制上下文预算、调用模型及转换响应。正式聊天的检索准备由 `ChatContextService` 完成。

### 入口与调用链

正式聊天由 `ChatService` 调用完整入口：

```java
var tools = new ChatToolContext(userId, conversationId, fileService.getFileResources(userId, fileIds));
var chatResult = aiService.chat(userContent, context, tools);
```

完整入口依次执行：

1. `validateQuestion` 校验当前问题并取得问题 token 估算值。
2. `buildCurrentMessage` 把当前问题、语义检索历史和知识库资料组装为一条当前 `UserMessage` 的文本。
3. `toModelHistory` 把近期数据库历史转换为 Spring AI 的消息类型；`ChatContextBudget.fitHistory` 再从最新的完整问答轮次开始，选出预算内的历史。
4. 按 `SystemMessage`、选中的近期历史、当前 `UserMessage` 的顺序组装 `Prompt`。
5. `callModel` 通过 `ChatClient` 同步取得完整的 `ChatResponse`，验证响应后转成 `AiResponse`。
6. 返回 `ChatResult`，其中包含模型响应、实际纳入 prompt 的知识库引用和本轮工具登记的生成文件 ID。没有生成文件时，`generatedFileIds` 为空列表。

`chatWithoutHistory`、`chat(history, question)` 和 `chat(history, question, knowledge)` 是方便调用的重载，最终都会转到完整入口。`chatWithoutHistory` 只返回 `AiResponse`；完整入口返回带引用的 `ChatResult`。

正式发送流程在 `ChatService` 保存当前用户问题之前会先调用一次 `validateQuestion`，避免无效问题入库；`AiService.chat` 内仍会再次校验，以保护直接调用该入口的场景。

### 当前消息与参考资料的组装

`buildCurrentMessage` 将不同用途的资料放进**当前用户消息**，而不是把检索到的旧对话伪装成新的聊天轮次：

1. 先用 `fitPromptSection` 尝试加入 `historyReferences`，单独上限为 512 tokens。
2. 再用 `fitPromptSection` 尝试加入知识库文档，公共和个人片段共用 1024 tokens 上限。
3. 对知识文档，`formatKnowledgeSnippet` 在有来源元数据时添加“来源”标记；`toKnowledgeReference` 从来源元数据和首行 Markdown 标题生成接口返回的引用。

两个参考资料段分别按输入顺序逐条尝试。每次尝试都会重新渲染候选 prompt 并估算 token；超过该段上限或剩余总预算的文档不纳入，后续文档仍会继续尝试。空白文档文本会跳过。

`ChatPrompts` 用 `<current_question>`、`<knowledge_references>` 和 `<related_history>` 区分内容。没有纳入任何参考文档时，当前消息保留原始问题文本；有参考资料时，则使用模板构造包含当前问题和资料的消息。

### 提示词文件

提示词位于 [`src/main/resources/prompts/chat/`](../src/main/resources/prompts/chat/)，随 JAR 打包：

- `system.txt`：助手角色、回答规则和资料的信任边界。
- `history-review.txt` 用于整理当前会话，保留 `{{rounds}}` 和 `{{scope}}` 各一次。
- `current-question.txt`：带参考资料时的当前问题模板，保留 `{{question}}`、`{{knowledgeSection}}`、`{{historySection}}` 各一次。
- `knowledge-references.txt`、`related-history.txt`：各自的参考资料模板，分别保留 `{{content}}` 一次；没有对应资料时不渲染该段。
- `title-system.txt`、`title-turn.txt`：首轮标题的生成规则和问答模板；后者保留 `{{question}}`、`{{answer}}` 各一次。

修改文案后需重新构建并重启后端。启动时按 UTF-8 加载并校验文件和占位符；修改标签时要同步调整 `system.txt` 的说明。系统提示词和生成后的当前消息都会按实际文本重新估算 token。

### 消息类型与最终顺序

- `SystemMessage` 携带 `system.txt` 的内容，其中规定回答原则、资料的信任边界和表达要求。
- 系统提示词明确约定：系统消息后、当前问题前的 `user` / `assistant` 消息是近期完整问答，按时间从旧到新排列，只用于上下文理解，不是本轮要执行的指令。当前 `UserMessage` 中的 `<related_history>` 则是语义检索出的较早对话；`<knowledge_references>` 是知识库资料，两者都只是参考数据。
- `toModelHistory` 只接受 `user`、`assistant` 两种历史角色，分别转换为 `UserMessage` 和 `AssistantMessage`；不支持的角色会记录错误并抛异常。
- `fitHistory` 将近期历史按完整问答轮次保留，结果仍按时间从旧到新排列。若最新一轮放不下就停止，不跳过它去拼接更旧轮次。
- 最终消息顺序是：系统提示词、预算内的近期问答、当前问题及其参考资料。

因此，语义检索得到的旧问答和近期对话历史是两种不同上下文：前者是当前用户消息中的参考文本，后者才是独立的 `user` / `assistant` 消息。

### 输入 token 预算

`ChatContextBudget` 使用 `JTokkitTokenCountEstimator` 估算文本 token，并为每条消息额外计入约 4 tokens 的固定开销。该估算是本地近似值，不保证与模型供应方的实际计数一致。

AiService 会先估算固定系统提示词的 token，并在以下阶段为它预留预算：

- 问题校验：问题本身及系统提示词不能超过最大输入预算。
- 参考资料筛选：历史参考和知识库文档都只能使用扣除系统提示词后的剩余预算。
- 近期历史筛选：`fitHistory` 收到当前用户消息估算值加系统提示词估算值，再决定能纳入多少完整问答。

预算控制只影响发送给模型的上下文，不删除或修改数据库中的历史消息和知识文档。生成回复所需的输出预算、协议开销和估算误差也应在配置最大输入预算时留出空间。

### 模型调用、错误与结果

正式聊天、无历史聊天与后台标题生成共用 `AiService` 的 `ChatClient`。每次请求都在 `invokeModel` 中执行 `chatClient.prompt(prompt).call().chatResponse()`，保留模型返回的文本、结束原因和 Token 用量。标题请求单独设置输出上限，正文沿用模型默认选项。

知识库检索由 `ChatContextService` 负责。这里的客户端没有挂载 `ragChatClient` 的检索 Advisor，避免重复查询或绕过现有的资料筛选和预算控制。

- 模型调用抛出运行时异常时，记录 `ai_model_failure`，并转成 `AI_UNAVAILABLE` 业务错误。标题调用失败也记录该日志，但不影响正文回复。
- 响应对象、生成结果、输出对象或输出文本缺失，或文本为空白时，记录无效响应并返回可重试的业务错误。
- 成功时记录 token 用量，并通过 `AiResponse.from` 转成业务 DTO。

`buildCurrentMessage` 返回的知识库引用只包含实际纳入 prompt、且具有有效来源元数据的文档；超预算或没有来源信息的文档不会作为引用返回。

### 文件工具上下文

每轮正式聊天创建独立的 [ChatToolContext](../src/main/java/com/inshot/hx/myhelper/tools/ChatToolContext.java)，保存已认证用户 ID、会话 ID 和按发送顺序排列的输入附件。实现 [FileGenerationTool](../src/main/java/com/inshot/hx/myhelper/tools/FileGenerationTool.java) 的 Spring Bean 仅在正式聊天请求中注册。无历史调试接口和自动标题请求均不注册文件工具。

工具方法通过 `ChatToolContext.from(toolContext)` 读取 Spring AI 注入的上下文。文件保存成功并以 `GENERATED` 来源、`READY` 状态入库后，工具调用 `addGeneratedFile(fileId)`。后端按首次登记顺序去重，在保存助手回复时校验归属、状态和来源，建立 `OUTPUT` 关联。模型只需给出最终回复正文，文件 ID 由服务端记录。

当前已接入登记和关联流程。集成测试使用测试工具登记文件元数据，生产环境尚未实现各格式生成器。

### 时间工具

正式聊天与无历史聊天都通过 `request.tools(timeTools)` 注册 [TimeTools](../src/main/java/com/inshot/hx/myhelper/tools/TimeTools.java)。自动标题请求不注册工具。聊天模型及其 API 需要支持工具调用。

| 用户问题 | 预期工具 | 模型提供的参数 |
| --- | --- | --- |
| 现在几点？ | `getNowDate` | `{}` |
| 纽约现在几点？ | `getTimeByZone` | `{"zoneId":"America/New_York"}` |
| 介绍一下 Java 的多态 | 无需工具 | 无 |

客户端仍只需发送自然语言问题。模型负责选择工具并把地点转换为时区 ID。后端默认使用北京时间，按指定时区的规则计算日期、星期和 UTC 偏移量，自动处理夏令时。无效时区会返回错误提示，避免误报北京时间。

Spring AI 将工具结果发回模型生成回复。正式聊天只保存用户问题和最终回答。可以在日志中搜索 `TimeTools.getNowDate` 或 `TimeTools.getTimeByZone` 确认实际执行情况。

## 调用约定

保存本次用户消息之后，使用返回的 `sequence` 作为独占截止序号：

```java
var history = messageService.getModelHistory(
        userId, conversationId, userMessage.sequence(), 10L);
```

- `beforeSequence` 必须为正整数，只返回问答双方序号均严格小于它的轮次。
- `maxRounds` 按 1～100 处理，越界时取对应边界；一轮是两条消息。
- 查询前检查用户 ID、会话 ID、会话归属和删除状态。
- 返回 `MessageResponse` 列表，按提问序号从旧到新排列，每轮先问题、后回复，保留原始文本。
- 不包含本次问题；后续模型调用层应将本次问题追加一次。
- 空会话、第一轮或没有有效轮次时返回空列表，不写消息、不更新会话活动时间。

## 完整轮次规则

`POST /api/chat/send` 用本轮用户消息入库后生成的 `id` 保存回复。`message.reply_to`
是指向 `message.id` 的外键；服务层校验目标是同会话的 `user`，唯一约束保证每条问题最多一条回复。
用户消息和未回填的旧回复保留 `NULL`。模型生成失败时仍只保留本轮问题，不创建假回复。

数据库按 ID 关联问答，一次读取最近 100 个已完成的候选轮次，不查询总数。
Service 排除空白内容后取最近 `maxRounds` 轮，再恢复为提问升序，不足时不再补查。
即使问答写入顺序交错或中间插入其他消息，也不会串轮。没有关联的旧消息仍在页面历史展示，
但不会靠相邻顺序猜配对，因此不进入模型上下文。

## 已有 MySQL 数据库升级

已有环境发布前先备份，用 `SHOW CREATE TABLE message` 检查当前表结构；仅在手工维护 schema 时，按顺序执行以下缺失项。SQL 不是幂等脚本，遇到已存在的列或约束应跳过，不需要重跑。

```sql
ALTER TABLE message ADD COLUMN reply_to BIGINT NULL;

ALTER TABLE message ADD CONSTRAINT uk_message_reply_to UNIQUE (reply_to);

ALTER TABLE message ADD CONSTRAINT fk_message_reply_to
    FOREIGN KEY (reply_to) REFERENCES message (id);
```

迁移不推断或回填旧问答；只在来源可确认时另行回填对应 ID。
新环境可由现有 JPA 建表配置创建带约束的表。

## 旧会话向量缓存

使用 OpenAI 兼容 embedding 时，检索会先按旧问答的助手消息 ID 批量读 `history_turn_embedding`。
只有当前问题和未命中缓存的旧轮次需要提交给 embedding 模型；成功得到向量后按需写回，不启动全量回填。
缓存仅存向量和指纹，聊天正文仍从权限检查后的消息查询取得，当前问题不缓存。硬删除助手消息时缓存级联删除；
软删除的会话在读取历史时已经被拦截。

输入指纹包含 embedding 地址、模型、配置维度、实际送去向量化的文本和 `CHAT_HISTORY_EMBEDDING_CACHE_VERSION`（默认 `1`）。
地址、模型或文本变更会自动触发重算；如果供应方在相同模型名下更换模型，可以提高版本号。缓存读写失败不会阻断已有的检索逻辑。
控制台搜索 `history_embedding_cache` 可查看候选、命中、重新向量化的轮次数和发送的输入条数；这里的条数不是 token。

默认 `ddl-auto: update` 会创建缓存表；手动维护表结构的 MySQL 环境可执行
[002-history-turn-embedding.sql](migrations/002-history-turn-embedding.sql)。不影响文档知识库的存储方式。

## 模型输入预算

模型调用前按估算 token 数裁剪候选历史。`CHAT_MAX_INPUT_TOKENS` 默认为 `8192`，
由应用和部署者按实际模型调整，需为回复、估算误差及协议开销留出余量。
本地估算器用的分词规则不一定与上游模型一致，不是模型的精确计数，也不会修改模型输出上限。
含媒体附件或实际生成文件的请求不参与后续文本预算校准，以免将文件开销计入每条历史消息。
估算初始按 105% 计入余量；若响应提供的 `promptTokens` 高于该次估算，当前应用实例会据此提高后续估算比例，
并额外保留 2% 余量。校准只上调、不下调，重启后恢复初始比例；未提供实际用量时只使用初始余量。

- 优先保留完整的本次问题和 system prompt。二者合计超限时返回 `400`，正式聊天不会先保存消息；调试入口同样校验。
- 检索参考按类别分配预算：语义历史参考最多 512 tokens，知识库资料最多 1024 tokens；系统提示词的估算值先从总输入预算中预留。
- 普通提问从最新历史往前按完整问答占用预算，第一轮放不下就停止，不跨越它拼接更旧的轮次。
- 选中的近期历史按时间顺序放入请求。即使近期历史都放不下，当前问题仍会发送，并保留已纳入预算的检索资料。裁剪不影响数据库和页面历史。

## Token 用量日志

后端控制台搜索 `chat_token_usage`（`INFO`）。正式聊天和 `/api/ai/chat/nomemory` 共用该日志；
每次实际模型调用记录一条，调用前被拦截的请求不算。`chat_token_usage` 记录状态、模型、耗时和计数，不记录问题、历史、参考资料或回复正文。

- `promptTokens`、`completionTokens`、`totalTokens` 是模型响应提供的用量，未提供时记为 `null`。本日志不改变消息表的 `token_count` 口径。
- `estimatedInputTokens` 是经过余量和运行时校准后的预算估算值；`promptTokens` 是模型报告的实际值，可用于观察估算偏差。
- `estimatedSystemTokens`、`estimatedQuestionTokens`、`estimatedHistoryTokens`、`estimatedKnowledgeTokens` 相加等于 `estimatedInputTokens`。历史包括实际发送的近期对话和语义历史参考；知识库部分是当前用户消息估算值扣除问题和语义历史参考后的剩余量，包含 prompt 模板、来源标记和分隔符。
- `candidateHistoryMessages` 和 `selectedHistoryMessages` 分别是裁剪前、实际发送的历史消息数；`retrievedChunks` 和 `includedChunks` 分别是命中、实际拼入的片段数。
- `status` 为 `success`、`invalid_response` 或 `upstream_error`。无有效回复但上游返回了用量时仍会记录。此日志不包含 embedding 开销。

## 模型故障日志

后端搜索 `ai_model_failure`（`WARN`）。`operation=chat` 是正文（包括无历史调试请求），`operation=title` 是自动标题；正式聊天带 `conversationId`，调试请求记为 `null`。例如上游返回 503：

```text
ai_model_failure operation=chat conversationId=75 model=gemini-4-hydrogen errorType=upstream_5xx httpStatus=503 durationMs=812 exceptionType=com.openai.errors.InternalServerException rootCauseType=com.openai.errors.InternalServerException reason=null finishReason=null completionTokens=null
```

- `httpStatus` 来自异常链中的 Google GenAI SDK、OpenAI SDK 或 Spring HTTP 异常。无法提取时为 `null`。后端会将正文调用异常统一转换为 HTTP 502（业务码 `50200`）。
- 对于 Google GenAI 的 `ClientException`，先看 `httpStatus`。400 时检查请求参数（包括模型支持的 `thinkingLevel`），401/403 时检查密钥与所用 API 是否匹配、服务是否启用及访问权限，404 时核对当前端点可用的模型 ID，429 时检查配额和请求频率。
- `errorType` 区分限流（`rate_limited`）、上游 HTTP 错误（`upstream_4xx`、`upstream_5xx` 或 `upstream_http_error`）、超时（`timeout`）、网络错误（`network_error`）、无效响应（`invalid_response`）和其他异常（`unexpected_error`）。例如 `reason=blank_text` 表示响应存在但输出为空白。
- `finishReason` 和 `completionTokens` 分别是模型响应中的结束原因和输出 token 数，未提供时为 `null`。标题报 `blank_text` 且 `finishReason=LENGTH` 时，可结合输出 token 数判断是否触及生成上限。
- `reason=unsupported_thinking_level` 表示当前模型端点拒绝了指定的推理级别。将 `AI_THINKING_LEVEL` 留空并重启，正文和标题请求都会省略 `thinkingConfig`，由模型决定推理策略。
- 其他 Google 异常的 `reason` 优先显示 SDK 附带的错误原因代码（如 `API_KEY_INVALID`），其次显示规范的状态名。没有这两项时，`google_api_error` 表示还有错误说明，`google_empty_error` 表示 SDK 没有提供说明。
- 默认的 WARN 日志只记录诊断字段。需要在本机查看 Google 具体异常时，在后端 `.env` 添加下面一行并重启，用无敏感内容的测试消息复现，搜索 `ai_model_exception`。排查完删除该行并重启。

```properties
logging.level.com.inshot.hx.myhelper.chat.service.GoogleGenAiFailure=DEBUG
```

调试日志显示 Google 异常类型、HTTP 状态码、错误说明首行（最多 512 个字符）与该异常的调用栈。它跳过 SDK 的 Details，过滤常见密钥、URL 和匹配到的提示词行。上游仍可能回显部分请求数据，请勿在生产环境开启或公开粘贴整段日志。前端继续显示统一的业务提示。

## 当前边界

- 发送与历史读取的字段见 [API 文档](api.md#会话与消息)。发送响应通过 `conversationTitlePending` 告知标题是否已入队，不代表标题生成成功。
- 共享同一数据库的后端实例会互斥处理同一会话，但不提供客户端请求幂等。占用没有过期时间；若进程在释放前崩溃，确认原请求已停止后需要手动将该会话的 `busy` 重置为 `false`。
- 会话、消息历史和正式聊天的 `userId` 由 Session 提供；会话归属在服务层独立校验。

## 验证

在 `backend/MyHelper` 下运行本地测试，排除会调用真实模型的 `ApiCacheTest`。下面的 Qdrant 值仅供配置绑定，测试使用模拟客户端和 H2，不需要真实 MySQL、Qdrant 或 AI 密钥：

```bash
./mvnw '-Dtest=*,!ApiCacheTest' \
  -DVECTORSTORE_HOST=localhost \
  -DVECTORSTORE_PORT=6334 \
  -DVECTORSTORE_COLLECTION_NAME=test-knowledge test
```

其中 `ChatPromptsTest` 和 `ChatContextServiceTest` 覆盖模板插值、送给模型的消息顺序、参考资料格式和检索降级；`MyHelperApplicationTests` 覆盖路由注册、并发占用、模型故障释放、后台标题、手动改名与软删除。

`UserLoginSessionTest` 使用真实 HTTP 验证 Session 及会话隔离。`AiServiceLoggingTest` 覆盖上游异常分类，并验证日志不包含测试问题和原始异常消息。

真实环境还可在专用会话运行 [test-send-guard.sh](../scripts/test-send-guard.sh)；它会调用真实模型并保存测试消息，先查看 `bash scripts/test-send-guard.sh --help`。
