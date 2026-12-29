# JPA 实体映射

以[当前数据库结构](../database.md)为准。下表用于定位实体与仓库代码，不是另一个建表规范。

| 数据与用途 | 实体包 | 对应 Repository |
| --- | --- | --- |
| 用户 `user` | `com.inshot.hx.myhelper.entity` | `repository.UserRepository` |
| 会话 `conversation` | `com.inshot.hx.myhelper.chat.persistence` | `chat.persistence.ConversationRepository` |
| 消息 `message` | `com.inshot.hx.myhelper.chat.persistence` | `chat.persistence.MessageRepository` |
| 会话文件 `stored_file` | `com.inshot.hx.myhelper.file.persistence` | `file.persistence.StoredFileRepository` |
| 消息与文件关联 `message_file` | `com.inshot.hx.myhelper.file.persistence` | `file.persistence.MessageFileRepository` |
| 问答向量缓存 `history_turn_embedding` | `com.inshot.hx.myhelper.chat.persistence` | `chat.persistence.HistoryTurnEmbeddingRepository` |
| 保留的 MySQL 文档知识库 `knowledge_base`、`knowledge_document`、`knowledge_chunk` | `com.inshot.hx.myhelper.entity` | 根包下的 `repository.Knowledge*Repository` |

用户主键为 `VARCHAR(16)`，调用注册服务时由服务端生成；会话和消息是自增 `Long`，缓存表用助手消息 ID 作主键。`user` 表和 `message.sequence` 使用带引号的标识符映射。聊天侧关联用懒加载，通过仓库按会话查询消息，不在会话对象维护全量消息集合。`MessageRoleConverter` 将角色保存为小写，消息状态按枚举名称保存；现有发送流程在保存成功后返回 `COMPLETED` 消息。

HTTP 响应使用 DTO，不直接序列化 JPA 实体、懒加载关联或密码哈希。`reply_to` 只在助手回复时写入，关联同会话的用户问题；旧问题或未配对的回复可为空。`BaseTimeEntity` 为用户、会话和消息维护时间，保存消息时显式更新会话活动时间。

MySQL 文档知识库映射保留，但实际文档 API 和聊天检索使用 Qdrant。当前不存在 `AiGeneration` 实体，也没有 `ai_generation` 写入流程。

相关测试可在后端目录运行 `./mvnw -Dtest=MyHelperApplicationTests test`，使用 H2 和模拟模型覆盖聊天事务及会话占用行为。它不替代真实 MySQL 上的 schema 和索引验收。
