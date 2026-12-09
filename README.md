# MyHelper 个人助手

MyHelper 是一个基于 Vue 与 Spring Boot / Spring AI 的同步聊天应用。MySQL 保存用户、会话和消息；启用 embedding 后可以检索旧问答，启用 Qdrant 知识库后可以检索公共和个人 Markdown 资料。

当前支持后端注册、按用户 ID 进入聊天、会话与历史消息查看、同步发送、首轮回复后的后台标题生成，以及可选知识库。**没有密码登录、Token、会话删除接口、SSE 或离线演示模式**。用户 ID 不是认证凭据，当前应用仅适合本地开发或可信联调环境。

## 本地启动

后端需要 JDK 21、已创建的 MySQL 数据库，以及 OpenAI 兼容的聊天模型配置。先进入后端目录，首次设置时复制配置样例：

```sh
cd backend/MyHelper
test -e .env || cp .env.example .env
```

在 `.env` 中填写 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`AI_BASE_URL`、`AI_API_KEY` 和 `AI_MODEL`。建议在 `DB_URL` 中填写完整 JDBC 地址和库名。聊天模型按配置选择，不绑定 Gemini；基础地址填写提供商的 API 根路径，不追加 `/chat/completions`。不要提交 `.env` 或真实凭据。

只跑基本聊天时，把样例里的 `KNOWLEDGE_ENABLED`、`KNOWLEDGE_UPLOAD_ENABLED`、`KNOWLEDGE_DEBUG_ENABLED` 设为 `false`，并把 `AI_EMBEDDING_PROVIDER` 设为 `none`；无需 Qdrant 或 embedding 密钥。配置好后，在同一目录执行：

```sh
./mvnw spring-boot:run
```

后端默认监听 `http://localhost:8080`。先用[注册接口](backend/MyHelper/docs/api.md#用户注册)取得用户 ID。然后从仓库根目录另开终端：

```sh
cd frontend/MyHelper
npm install
npm run dev
```

Node.js 版本要求为 `^22.18.0 || >=24.12.0`。打开 Vite 显示的本地地址，输入注册的 ID 即可进入聊天。Vite 会将 `/api` 代理到 `http://localhost:8080`。

## 当前目录

以仓库根目录为基准：

```text
backend/MyHelper/
├── pom.xml
├── src/main/java/com/inshot/hx/myhelper/
│   ├── MyHelperApplication.java
│   ├── chat/                   # 聊天、AI、会话、消息、短期上下文
│   │   ├── api/                # HTTP 入口；请求和响应放在 api/dto/
│   │   ├── service/            # 发送、上下文、模型调用和后台标题
│   │   ├── persistence/        # JPA 实体、转换器和 Repository
│   │   └── config/             # 聊天模型定制与标题执行器
│   ├── common/                 # 统一响应和异常处理
│   └── controller/、service/、dto/、entity/、repository/、config/、tools/
│                               # 用户、知识库、公共实体基类等，仍按层组织
├── src/main/resources/         # application.yml、prompts/chat/
├── src/test/java/              # Spring 集成测试和 Mockito 单元测试
├── docs/
└── scripts/
frontend/MyHelper/
├── public/
├── src/views/                  # ChatView.vue、LoginView.vue 等页面
├── src/router/
├── src/chatApi.js
├── src/userSession.js
└── vite.config.js
```

后端是一个 Maven 工程：聊天已经按功能归包，用户和知识库暂时沿用原分层包，当前没有单独的 `user/` 或 `knowledge/` 模块。

## 文档

- [API 路由、注册示例和知识库配置](backend/MyHelper/docs/api.md)
- [统一响应、状态码和异常处理](backend/MyHelper/docs/api-response.md)
- [消息发送、模型上下文和离线测试](backend/MyHelper/docs/model-message-history.md)
- [当前数据库结构与升级](backend/MyHelper/docs/database.md)
- [前端使用说明](frontend/MyHelper/README.md)
- [技术方案与后续规划](个人助手agent技术方案.md)
