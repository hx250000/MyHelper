# 当前数据库结构

以当前 JPA 实体映射和 SQL 为准。本地默认使用 MySQL，`spring.jpa.hibernate.ddl-auto=update`；H2 的 MySQL 兼容模式仅用于测试。应用不会创建 MySQL 数据库本身，启动前须先创建库并配置数据源。

## 当前使用的表

| 表 | 主键与关系 | 字段与约束 |
| --- | --- | --- |
| `user` | `id VARCHAR(16)`，注册服务生成 | `username VARCHAR(64)` 唯一；`password_hash VARCHAR(255)` 由注册写入 BCrypt 哈希；另含创建、更新时间 |
| `conversation` | 自增 `id BIGINT`；`user_id` 必须关联 `user.id` | `title VARCHAR(255)`（应用默认「新对话」）、`model_name VARCHAR(100)`、`deleted`、`busy`、创建和更新时间；索引 `(user_id, deleted, updated_at)` |
| `message` | 自增 `id BIGINT`；`conversation_id` 必须关联会话；可空 `reply_to` 指向问题消息 | `role`、`content LONGTEXT`、`sequence`、`status`、`model_name`、`token_count`、可空 `reference_sources JSON`、创建和更新时间；`(conversation_id, sequence)`、`reply_to` 各有唯一约束，另有 `(conversation_id, created_at)` 索引 |
| `history_turn_embedding` | `assistant_message_id` 同时是主键及指向 `message.id` 的外键，外键级联删除 | `input_fingerprint VARCHAR(64)`、`embedding BLOB`；旧问答语义检索时按需写入的可重建缓存 |
| `stored_file` | 自增 `id BIGINT`，关联用户和会话 | 对外 UUID `file_id` 与存储键 `storage_key` 各自唯一，另存文件名、格式、MIME 类型、字节数、来源、状态和可选过期时间 |
| `message_file` | 自增 `id BIGINT`，`message_id` 关联消息，`file_id` 指向 `stored_file.id` | 同一消息内文件和序号各自唯一，`sort_order` 从 1 开始。硬删除消息时级联删除关联行，保留文件记录 |

文件可以先于消息保存，所属用户取自会话。发送时传入公开的 `stored_file.file_id`（UUID），服务在锁定会话、校验当前用户和会话状态后批量查找文件。消息和关联行在同一事务提交，只有本用户、本会话中已就绪且未过期的文件可以绑定。历史查询按 `message_file.message_id` 分组，按 `sort_order` 排序。

文件来源（`UPLOAD`、`GENERATED`）固定。用户消息关联输入（`INPUT`），助手消息只能关联生成文件作为输出（`OUTPUT`）。同一个生成文件可在后续问题中再次作为输入，无需复制文件。

用户、会话和消息时间由 `BaseTimeEntity` 的 JPA 生命周期回调维护。消息写入会显式更新会话活动时间；标题由后台在首个完整问答保存后生成，条件更新只写仍未删除且使用默认标题的会话，不靠该 SQL 更新活动时间。

`message.role` 通过转换器以小写保存，当前聊天写入 `user`、`assistant`；`status` 以枚举名称保存，当前发送流程只写入 `COMPLETED` 的问题和回复。收到模型输出后才保存回复，不预建 `PENDING` 回复。助手消息的 `token_count` 记录响应中的输出量（不存在用量对象时写 0）；用户消息不写用量。`reply_to` 的同会话和用户角色约束由服务检查；未配对的旧消息仍可在历史中读取，但不进入模型上下文。

`reference_sources` 随助手回复一并入库，保存生成时的文件名数组。没有来源时列值为空，API 返回空数组；旧消息不回填。历史读取不检查当前知识库索引，因此文档重传或删除不改变已保存的文件名。

## 会话并发与事务

`conversation.busy` 初始为 `false`。发送开始时以条件更新抢占，结束或业务异常时在 `finally` 中另开短事务释放。写消息时锁会话行，再从该会话最大 `sequence` 分配下一序号。问题、正文回复分开提交，模型调用在数据库事务外；模型失败不回滚已保存的问题。占用没有超时时间，进程在释放前崩溃时需确认原请求已停止再人工恢复。

会话重命名在短事务内锁住会话行，确认归属和删除状态后更新标题。后台标题生成不持有该锁调用模型，写回时只更新未删除且标题仍为默认值的会话。

软删除在同一事务内锁住会话行，确认无消息处理占用后设置 `deleted`，不会移除历史消息或其历史向量缓存。会话列表在查询时排除已删除项；历史读取、消息发送和标题写入也检查此标记。发送抢占在同一行锁下检查删除状态，避免与删除并发时将已删除会话误报为处理中。

## 文档知识库

- 实际文档知识库在 Qdrant 保存公共和个人 Markdown 切片及向量。文档检索与 `history_turn_embedding` 的聊天历史缓存是两条独立链路。
- MySQL 的 `knowledge_base`、`knowledge_document`、`knowledge_chunk` 仍是已映射的实体，启用 JPA 自动建表时可能出现；保留的 `PersistentKnowledgeService` 不参与当前 HTTP 知识库读写或聊天检索。不要据这些表判断 Qdrant 文档是否已导入。

## 建库、升级与核对

- 新开发环境可由 Hibernate 按当前映射创建缺失表，`ddl-auto=update` 不是上线迁移流程。
- 已有环境应先备份并核对实际 schema。`reply_to` 的手工升级示例及旧消息规则见[模型历史的数据库升级说明](model-message-history.md#已有-mysql-数据库升级)，历史缓存表脚本见 [002-history-turn-embedding.sql](migrations/002-history-turn-embedding.sql)。这些 SQL 不是应用自动执行的迁移。
- 手动维护 schema 时，部署历史参考文档功能前执行 [003-message-reference-sources.sql](migrations/003-message-reference-sources.sql) 添加缺失列。
- 手动维护 schema 时，部署消息附件功能前执行 [004-message-file.sql](migrations/004-message-file.sql) 创建文件和消息关联表。
- 实体与包位置见[JPA 映射说明](addition/entity-mapping.md)。

`ai_generation`、`ai_model_call`、SSE 持久化和长期记忆均未落地。原设计保留在[数据库早期设计方案](design/database-proposal.md)，不要用它作为当前建表基准。
