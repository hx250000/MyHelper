# MyHelper 个人助手

MyHelper 是一个基于 Vue 与 Spring Boot / Spring AI 的个人聊天助手。MySQL 保存用户、会话和消息；启用 embedding 后可检索同一会话中的旧问答，启用 Qdrant 知识库后可检索公共和个人 Markdown 资料。

## 当前功能

- 聊天：支持同步多轮问答、历史消息和 Markdown 渲染。引用了知识库资料的助手回复可展开查看参考文件名。
- 会话：支持新建、查看历史、重命名和删除，首轮回复完成后可自动生成标题。删除会话会将它从列表中隐藏，不会清除数据库中的历史消息。
- 知识库（可选）：支持个人 Markdown 文档上传、同名替换、索引片段预览和删除，也可以同时搜索公共库和个人库。

注册后可使用用户名和密码登录。会话、消息历史、正式聊天和个人知识库接口（含全局搜索）已通过服务端 Session 识别用户；公共知识库读写、调试等接口暂未接入鉴权，**不应直接公开部署**。聊天暂不支持 SSE 流式输出，也没有离线演示模式。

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

后端默认监听 `http://localhost:8080`。从仓库根目录另开终端启动前端：

```sh
cd frontend/MyHelper
npm install
npm run dev
```

Node.js 版本要求为 `^22.18.0 || >=24.12.0`。打开 Vite 显示的本地地址，没有账号可从登录页点击「注册账号」，注册后使用用户名和密码登录。Vite 会将 `/api` 代理到 `http://localhost:8080`。

如需上传、预览或搜索文档，按 [Qdrant 知识库配置](backend/MyHelper/docs/api.md#qdrant-知识库)启用知识库及其管理接口。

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
│   └── controller/、service/、dto/、entity/、repository/、config/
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
