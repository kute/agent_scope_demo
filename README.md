<!-- Keep these links. Translations will automatically update with the README. -->
[Deutsch](https://zdoc.app/de/kute/agent_scope_demo) | 
[English](https://zdoc.app/en/kute/agent_scope_demo) | 
[Español](https://zdoc.app/es/kute/agent_scope_demo) | 
[Français](https://zdoc.app/fr/kute/agent_scope_demo) | 
[日本語](https://zdoc.app/ja/kute/agent_scope_demo) | 
[한국어](https://zdoc.app/ko/kute/agent_scope_demo) | 
[Português](https://zdoc.app/pt/kute/agent_scope_demo) | 
[Русский](https://zdoc.app/ru/kute/agent_scope_demo)

# agent_scope_demo

基于 **AgentScope Java 2.0.5** 与 **Spring Boot 3.1.12** 的基础 Agent 脚手架，覆盖核心组件与 Harness 能力。
Agent 装配以 AgentScope 2.0.5 官方文档的 Builder API 为主，Spring 负责配置绑定与 Bean 生命周期管理。
内置零构建聊天页面与管理后台（自动跟随系统浅色 / 深色），支持流式对话、思考过程、工具调用、HITL 确认、附件上传与 6 档权限模式；后端提供异步 Run API + SSE、Kafka 队列、模型配置热切换与多节点扩展能力。

项目按职责分为两层，**脚手架能力与演示初始化内容不混放**：

- `org.example.scaffold.*`：脚手架层。Agent 装配（配置绑定、模型、工具、中间件、权限、状态存储、`HarnessAgent`）、数据库持久化、AgentState 裁剪、工作区准备钩子都在这里；其中的工具、中间件是脚手架自带的示例实现，按业务替换即可，不属于演示初始化。
- `org.example.demo.*`：演示初始化与演示运行内容。只放“为了让示例跑起来而准备的初始化数据/流程”和演示驱动：示例工作区模板复制（`DemoWorkspaceInitializer`）、示例默认权限模板（`DemoPermissionConfiguration` / `DemoPermissionPolicy`）、演示运行器（`AgentDemoRunner`）、Channel 演示（`ChannelDemo`）。生产环境中这些工作区、权限配置应提前准备完备（或由部署流程/配置中心下发），可直接删除本包。

## 目录

- [界面预览](#界面预览)
- [文档](#文档)
- [运行](#运行)
  - [0. 外部依赖与数据库初始化（首次启动前必须执行）](#0-外部依赖与数据库初始化首次启动前必须执行)
  - [1. 配置模型](#1-配置模型)
  - [2. 启动](#2-启动)
  - [3. 异步 Run API 与 SSE](#3-异步-run-api-与-sse)
  - [4. 聊天页面](#4-聊天页面)
  - [5. 管理后台](#5-管理后台)
  - [6. 扩展能力与生产化配置](#6-扩展能力与生产化配置)
- [目录结构](#目录结构)
- [组件与代码映射](#组件与代码映射)
- [Spring 管理方式](#spring-管理方式)
- [数据库持久化（默认 SQLite，支持多数据库）](#数据库持久化默认-sqlite支持多数据库)
- [说明](#说明)

## 界面预览

聊天页面与管理后台共用同一套设计语言，自动跟随系统浅色 / 深色，零构建随应用打包。

| 聊天页面（浅色桌面端） | 聊天页面（深色桌面端） |
| - | - |
| ![聊天页面（浅色桌面端）](docs/images/chat-light-desktop.jpg) | ![聊天页面（深色桌面端）](docs/images/chat-dark-desktop.jpg) |

| 管理后台登录页（浅色） | 管理后台模型配置（深色） |
| - | - |
| ![管理后台登录页（浅色）](docs/images/admin-login-light.jpg) | ![管理后台模型配置（深色）](docs/images/admin-model-dark.jpg) |

移动端聊天页面：

<img src="docs/images/chat-light-mobile.jpg" alt="聊天页面（移动端）" width="320" />

## 文档

| 文档 | 内容 |
| - | - |
| [docs/脚手架说明文档.md](docs/脚手架说明文档.md) | 分层分模块的完整架构说明：每个组件的作用、调用链路、解决的问题，附源码讲解与架构图/时序图/状态机图，含数据模型、稳定性与安全设计清单、扩展点一览、生产化建议 |
| [docs/本地测试与二次开发指南.md](docs/本地测试与二次开发指南.md) | 本地环境准备、数据库初始化、四种启动方式、接口与页面验证、自动化测试与排查手册；二次开发步骤（新增工具/中间件/子 Agent/模型厂商/接口/表、自定义鉴权、替换队列与事件日志、权限与工作区定制）与提交前检查清单 |

## 运行

要求：**JDK 17+**（AgentScope Java 2.0.5 最低要求）。

> 注意：**Maven 自身也必须运行在 JDK 17+ 上**（不只是编译目标）。若终端 `JAVA_HOME` 指向 JDK 8，
> 加载 `spring-boot-maven-plugin:3.1.12`（class file version 61）会直接失败：
> `UnsupportedClassVersionError: ... this version of the Java Runtime only recognizes class file versions up to 52.0`。
> 多 JDK 环境下用 `scripts/dev-up.sh`（脚本内已固定切到 JDK 17），
> 或手动指定：`JAVA_HOME=$(/usr/libexec/java_home -v 17) mvn -q -pl starter spring-boot:run`。

### 0. 外部依赖与数据库初始化（首次启动前必须执行）

本地启动顺序固定为：**初始化 / 确认 SQLite 数据库 → 启动 Kafka 并等待健康检查通过 → 启动应用**。
应用启动时**不会自动建表**，只校验表是否存在；表不存在会快速失败并提示执行初始化脚本。
Kafka 是命令队列与事件日志的默认实现（`demo.run.queue=kafka`、`demo.run.event-log=kafka`），未启动 Kafka 时应用仍可启动，但创建 run 会返回 `503 RUNTIME_UNAVAILABLE`。

#### 0.1 数据库初始化与备份

建表语句单独维护在 `starter/src/main/resources/db/` 下，按数据库类型选择对应文件（脚本可重复执行）：

```bash
# 默认 SQLite（目录不存在时先创建）
mkdir -p .agentscope
sqlite3 .agentscope/agentscope.db < starter/src/main/resources/db/schema-sqlite.sql

# 其他数据库示例（当前仓库提供 MySQL / MariaDB 脚本）：
# mysql -h 127.0.0.1 -u root -p agent_demo < starter/src/main/resources/db/schema-mysql.sql
```

| 脚本 | 适用数据库 |
| - | - |
| `db/schema-sqlite.sql` | SQLite（默认） |
| `db/schema-mysql.sql` | MySQL / MariaDB |

初始化脚本会创建 9 张表：会话状态 `agentscope_sessions`、权限 `agentscope_permission_state`、模型配置 `agentscope_model_config`、run `agent_run`、消息 `conversation_message`，管理后台的 `agentscope_admin_config`（运行时覆盖项）、`agentscope_custom_tool`（自定义 HTTP 工具）、`agentscope_custom_skill`（自定义技能），以及聊天附件元数据 `agentscope_attachment`（字节不入库）。

> 旧库升级：重新执行一次脚本即可补齐管理后台的 3 张表（全部为 `CREATE TABLE IF NOT EXISTS`，可重复执行）。
> 权限档位列 `agentscope_permission_state.chat_level` 是**新增列**，脚本不会给已存在的表补列，旧库需手动执行一次：
> `ALTER TABLE agentscope_permission_state ADD COLUMN chat_level VARCHAR(16);`（未补列时应用仍可启动，权限规则照常生效，只是档位不会被记住）。

SQLite 默认文件为 `.agentscope/agentscope.db`（已忽略，不提交）。备份建议使用 SQLite 在线备份命令，避免直接复制正在写入的文件：

```bash
mkdir -p .agentscope/backups
sqlite3 .agentscope/agentscope.db ".backup '.agentscope/backups/agentscope-$(date +%Y%m%d-%H%M%S).db'"

# 恢复：停止应用与 Kafka 消费后，用备份文件替换数据库并重启
# cp .agentscope/backups/agentscope-YYYYMMDD-HHMMSS.db .agentscope/agentscope.db
```

> 多实例共享数据库时 SQLite 本地文件仅适合单机验证；跨主机多实例请按「数据库持久化 → 切换其他数据库」切换 MySQL / PostgreSQL 等共享数据库。

#### 0.2 Docker Compose 启动 Kafka（仅本地开发）

仓库根目录提供 `docker-compose.yml`，通过 Docker Compose 仅启动单节点 Kafka（KRaft 模式，无 ZooKeeper），带健康检查与命名卷持久化；数据库仍为本地 SQLite，不随 Compose 启动。

```bash
# 首次准备本地环境文件（.env 已忽略，不提交）
cp .env.example .env

# 方式一：脚本按顺序执行 docker compose up -d --wait 等待 Kafka 健康，再以 docker profile 启动应用
./scripts/dev-up.sh

# 方式二：手动分步执行
docker compose up -d --wait
mvn -q -pl starter spring-boot:run -Dspring-boot.run.profiles=docker

# 停止 Kafka（保留数据卷）；需要清理本地 Kafka 数据时追加 -v
docker compose down
```

- `.env` 只放本地非敏感默认值（端口、容器名、Topic 配置等）；Kafka SASL/SSL 等凭据只通过环境变量或未提交的 `.env` / 密钥管理注入，禁止写入仓库。
- `application-docker.yml` 只覆盖 `spring.kafka.bootstrap-servers`（默认 `localhost:9092`）与 `demo.run.role=all`，不切换 SQLite 数据源。
- Compose 仅用于本地开发与验证，单 broker / 副本数 1 不可直接用于生产；生产 Kafka 部署要求见下文「Kafka 生产部署注意事项」。

### 1. 配置模型

模型配置采用 **数据库优先 + Spring 配置兜底** 的分层方式：

- 数据库 `agentscope_model_config` 存在启用的默认配置（`id=1, enabled=1`）时优先使用；
  `provider` / `model_name` / `base_url` / `api_key_encrypted` / `stream` 为空时按字段继承 `demo.model.*`；
- 数据库无记录或记录被停用时，整体回退到 `demo.model.*`；
- 启动时由 `ModelConfigService` 加载配置并初始化模型；表缺失、配置非法、密文无法解密时快速失败；
- 两者都没有可用 API Key 时应用仍可启动，Runner 打印离线组件说明。

#### 1.1 Spring 配置兜底（`demo.model.*`）

Spring Properties，前缀 `demo.model`；不配置 API Key 也能启动并打印离线组件说明：

```bash
# 本地敏感配置（api-key / base-url / 模型名等）放在 starter/src/main/resources/application-local.yml，
# 该文件已加入 .gitignore，不会提交到 Git；可参考同目录 application.yml 中的 demo.model 结构。
export DASHSCOPE_API_KEY=sk-xxxx
# 也可使用 Spring 宽松绑定的环境变量（优先级高于 application.yml）：
# export DEMO_MODEL_API_KEY=sk-xxxx
# 或在 application-local.yml 中配置（默认激活 local profile）：
#   demo:
#     model:
#       provider: dashscope            # 可选：dashscope（阿里云百炼）/ openai（OpenAI 及兼容网关）
#       api-key: sk-xxxx
#       model-name: qwen-plus
#       base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
#       stream: true
# 也可用命令行参数覆盖：--demo.model.api-key=sk-xxxx

# 使用 OpenAI 或 OpenAI 兼容网关（DeepSeek / 企业内网网关 / vLLM 等）：
#   demo:
#     model:
#       provider: openai
#       api-key: sk-xxxx
#       base-url: https://api.openai.com/v1   # 兼容网关地址，provider=openai 时必填
#       model-name: gpt-4.1-mini
#       stream: true
```

#### 1.2 数据库配置与 API Key 加密

数据库 `agentscope_model_config` 只保存一条默认配置，API Key 以 AES-256-GCM 加密后的 `ENC1:`
密文写入 `api_key_encrypted`，不保存明文。主口令与盐值通过环境变量注入（不要提交到仓库）：

```bash
# password 至少 16 个字符；salt 为至少 16 位的偶数长度十六进制字符串
export AGENTSCOPE_MODEL_CRYPTO_PASSWORD='your-master-password-16+'
export AGENTSCOPE_MODEL_CRYPTO_SALT='0123456789abcdef0123456789abcdef'
```

- 写入 / 更新：注入 `ModelConfigService` 后调用 `saveConfig(ModelConfigInput)`，入参 API Key 会先加密再入库；
  未传新 Key 时保留原密文，`clearApiKey=true` 清除密文并改为继承 `demo.model.api-key`；
- 运行期刷新：外部直接修改数据库后调用 `ModelConfigService#refresh()`；新配置校验与模型构建成功后才原子替换
  当前模型，失败时保留旧模型并记录错误日志；
- 回退兜底：`ModelConfigService#clearConfig()` 删除数据库配置，重新使用 `demo.model.*`；
- 启动阶段不强制做远端模型连通性测试，避免模型服务抖动阻塞应用启动。

#### 1.3 HTTP 管理接口

服务启动后默认监听 `8081`（可通过 `SERVER_PORT` 或 `server.port` 覆盖），提供模型配置管理接口：

| 方法 | 路径 | 说明 |
| - | - | - |
| `GET` | `/api/model/config` | 查询当前生效配置（API Key 仅返回脱敏摘要） |
| `PUT` | `/api/model/config` | 保存 / 更新数据库默认配置并立即热切换 |
| `DELETE` | `/api/model/config` | 删除数据库配置并回退到 `demo.model.*` |
| `POST` | `/api/model/config/refresh` | 重新读取数据库并原子刷新模型 |

```bash
# 查询当前配置
curl http://localhost:8081/api/model/config

# 更新配置：apiKey 明文仅出现在请求中，服务端加密为 ENC1: 密文后入库
curl -X PUT http://localhost:8081/api/model/config \
  -H 'Content-Type: application/json' \
  -d '{"provider":"openai","modelName":"gpt-4.1-mini","baseUrl":"https://api.openai.com/v1",
       "apiKey":"sk-xxxxxx","stream":true,"enabled":true,"updatedBy":"admin"}'

# 外部直接改库后刷新
curl -X POST http://localhost:8081/api/model/config/refresh

# 清除数据库配置并回退 demo.model.*
curl -X DELETE http://localhost:8081/api/model/config
```

- API Key 留空且不传 `clearApiKey` 时保留已有密文；传 `"clearApiKey": true` 时清除密文并改为继承 `demo.model.api-key`。
- 参数非法返回 `400`，服务端状态异常（如未配置加密密钥、持久化失败）返回 `500`，错误体统一为
  `{"code":"...","message":"...","traceId":"..."}`。
- 该接口默认（鉴权关闭时）未受保护，仅用于内部管理 / 本地测试；生产环境需开启鉴权并在网关或安全层增加认证授权。

```java
// 示例：管理端 / CLI 注入 ModelConfigService 后保存配置并热刷新
modelConfigService.saveConfig(new ModelConfigInput(
        "openai", "gpt-4.1-mini", "https://api.openai.com/v1",
        "sk-xxxxxx", false, true, true, "admin"));

// 外部直接改库后手动刷新
modelConfigService.refresh();
```

#### 1.4 多节点 `/refresh` 与 MQ 适配说明

当前实现只刷新收到 HTTP 请求的节点。共享数据库保存配置事实，但不会主动通知其他节点；
`Model` 只存在各节点本地缓存中，不应序列化后通过 Redis 或 MQ 传输。

生产环境建议采用“**数据库提交 + 配置变更消息 + 各节点本地刷新**”：

1. 更新节点完成数据库写入后，发布一次轻量事件，例如 `agentscope-model-config-changed`；
   事件只需包含 `eventId`、`configId`、`occurredAt`，不得包含 API Key、密文或 `Model`。
2. 各应用节点消费事件后调用自己的 `ModelConfigService#refresh()`，重新读取数据库最新配置，
   再由 `ModelProvider` 按配置复用或创建本节点的 `Model`。
3. 重复消息是幂等的：消费者始终重读数据库最新值，而不是用消息内容覆盖配置；消费失败时保留旧模型，
   由 MQ 适配层负责重试、告警与死信处理。
4. 更新节点可以立即完成本节点热切换，再发送事件通知其他节点；发送失败要有日志和补偿机制，
   可增加低频定时刷新作为兜底，避免节点长期停留在旧配置。

接入时建议让应用层只依赖“配置变更发布器”和“配置变更事件处理器”，具体 MQ 放在适配器中；
这样本地实现与生产 RocketMQ / Kafka / RabbitMQ 等实现可以替换，模型创建与缓存逻辑不需要变化。

本地测试可按目标选择：

- **只验证发布 / 消费流程（单 JVM）**：直接使用 Spring `ApplicationEventPublisher` + `@EventListener`，
  无需额外中间件；它不是跨进程 MQ，不能用来验证多节点通知。
- **验证两个应用节点（跨进程）**：较简便的是本机 Redis Pub/Sub，例如
  `docker run --rm --name agentscope-redis -p 6379:6379 redis:7-alpine`，再启动两个不同
  `SERVER_PORT` 的应用实例。Redis Pub/Sub 不持久化消息，适合验证缓存刷新通知；节点启动时本就会读取
  数据库最新配置。若要求消息不丢失，应改用支持持久化与重试的 MQ，并保留定时刷新兜底。

### 2. 启动

```bash
# 服务模式（默认）：只提供 HTTP API、聊天页面与 Worker 执行链路，启动后不执行任何演示
mvn -q -pl starter spring-boot:run

# 引导式自动演示（需显式开启 demo.runner.enabled）
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments=--demo.runner.enabled=true

# 交互对话模式（支持 /state /plan /perm /clear /exit）
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments="--demo.runner.enabled=true --chat"

# Docker 沙箱模式（需要本机 Docker 可用）
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments="--demo.runner.enabled=true --demo.agent.sandbox-enabled=true"
```

多 JDK 环境下可改用 `scripts/dev-up.sh`：脚本内已固定切到 JDK 17（`/usr/libexec/java_home -v 17`），
再 `docker compose up -d --wait` 拉起 Kafka 并校验健康，最后以 `local` profile 启动应用。

```bash
scripts/dev-up.sh
```

命令行演示运行器 `AgentDemoRunner`（连同演示用长驻 `HarnessAgent`）由 `demo.runner.enabled` 控制，
**默认关闭**（`DEMO_RUNNER_ENABLED=false`）：关闭时容器中不注册这两个 Bean，启动后不会自动调用模型；
开启方式为 `--demo.runner.enabled=true` 或环境变量 `DEMO_RUNNER_ENABLED=true`。

`demo.agent.*` 下任意配置都可以用环境变量或命令行参数覆盖，配置定义见
`starter/src/main/resources/application.yml` 与 `AgentProperties`。默认激活 `local` profile，
可通过 `--spring.profiles.active=xxx` 或环境变量 `SPRING_PROFILES_ACTIVE` 切换；本地敏感配置放在
`starter/src/main/resources/application-local.yml`（已忽略，不提交）。

服务启动后打开 <http://localhost:8081/chat>（根路径 `/` 会自动重定向）即可使用内置聊天页面，
页面说明见下文「4. 聊天页面」。

### 3. 异步 Run API 与 SSE

WebFlux 提供长任务 Run API：`POST` 创建 run 后立即返回 `runId + streamUrl`，Worker 通过 Kafka 命令队列消费、
使用数据库租约/CAS 驱动 `AgentRuntime` 执行；SSE 从 Kafka 事件日志按 `{partition}:{offset}` 重放并 tail，
最终消息与 run 状态落 SQLite。默认 `demo.run.role=all`（API + Worker），多实例部署时可按 `api` / `worker` 拆分。

#### 3.1 REST 接口

| 方法 | 路径 | 说明 | 成功状态 |
| - | - | - | - |
| `POST` | `/api/chat/runs` | 创建 run（幂等键重放返回已有 run） | 新建 `202`；幂等命中 `200` |
| `GET` | `/api/chat/runs/{runId}` | 查询 run 状态、错误码/安全文案、用量与输出消息引用 | `200` |
| `GET` | `/api/chat/runs/{runId}/stream` | SSE 订阅 / 断线续流 | `200 text/event-stream` |
| `POST` | `/api/chat/runs/{runId}/cancel` | 显式取消 run（幂等） | 排队中直接取消 / 已终态 `200`；执行中受理 `202` |
| `GET` | `/api/chat/sessions/{sessionId}/messages` | 历史消息游标分页（`before={createdAt}:{messageId}`、`limit=1..100`，默认 20） | `200` |
| `GET` | `/api/chat/sessions` | 会话分页列表（`limit=1..100` 默认 50、`offset` 非负，默认 0），按最近活跃时间倒序 | `200` |
| `POST` | `/api/chat/sessions` | 分配新会话标识（会话在首次创建 run 时落库） | `201` |
| `DELETE` | `/api/chat/sessions/{sessionId}` | 删除会话及其消息；不存在或非本人 `404`，仍有活跃 run `409` | `204` |
| `POST` | `/api/chat/attachments` | 上传附件（multipart，字段名 `file`；可选 `?sessionId=`），返回附件引用 | `201` |
| `GET` | `/api/chat/attachments/{attachmentId}` | 读取附件字节（图片 inline，用于缩略图与历史展示） | `200` |
| `DELETE` | `/api/chat/attachments/{attachmentId}` | 删除尚未发送的附件 | `204` |
| `GET` | `/api/chat/sessions/{sessionId}/pending-confirmations` | 查询会话中等待人工确认（ASK 权限）的工具调用 | `200` |
| `GET` | `/api/chat/sessions/{sessionId}/permission-level` | 查询会话当前权限档位与全部可选档位 | `200` |
| `PUT` | `/api/chat/sessions/{sessionId}/permission-level` | 切换会话权限档位（`ask` / `accept_edits` / `auto` / `explore` / `dont_ask` / `full`，会话级持久化，下一次 run 生效） | `200` |
| `GET` | `/api/me` | 当前用户标识、角色与是否已认证 | `200` |
| `GET` | `/chat` | 聊天页面入口（`/` 会重定向到 `/chat`） | `200 text/html` |

创建 run 请求与响应示例：

```bash
curl -X POST http://localhost:8081/api/chat/runs \
  -H 'Content-Type: application/json' \
  -H 'X-API-Key: <api-key>' \
  -d '{"sessionId":"s-1","input":"请帮我总结这份文档","idempotencyKey":"idem-001"}'
```

```json
{
  "runId": "9ecce715-2415-48dc-aab3-daad5fab22a6",
  "sessionId": "s-1",
  "status": "QUEUED",
  "streamUrl": "/api/chat/runs/9ecce715-2415-48dc-aab3-daad5fab22a6/stream",
  "createdAt": 1700000000000
}
```

约定与错误码：

- 幂等键按 `(userId, idempotencyKey)` 唯一；同键同 `sessionId/input` 返回原 run（`200`），不同请求返回 `409 IDEMPOTENCY_CONFLICT`。
- 同一会话仅允许一个活跃 run（`QUEUED/RUNNING`），冲突返回 `409 RUN_ALREADY_ACTIVE` 并在 `details.activeRunId` 返回活跃 run；
  单用户活跃数上限返回 `429 ACTIVE_RUN_LIMIT_EXCEEDED`，创建频率超限返回 `429 RATE_LIMITED`。
- 输入为空、超长（`demo.run.max-input-chars`）或参数格式错误返回 `400 INVALID_ARGUMENT`；非本人或不存在统一返回 `404 RUN_NOT_FOUND`，不泄露资源是否存在。
- 取消语义：`QUEUED` 直接 CAS 到 `CANCELLED` 并写终态事件；`RUNNING` 写入 `cancel_requested=1`，Worker ≤1s 内检出并取消执行、保存已产生的非空部分输出、落 `CANCELLED`；已终态重复取消幂等。
- 数据库事务提交后同步投递 Kafka 命令；投递失败会将 run 收敛为 `FAILED / ENQUEUE_FAILED` 并返回 `503 RUNTIME_UNAVAILABLE`，不留下悬挂 `QUEUED`。
- 统一错误响应为 JSON：`{"code":"...","message":"...","traceId":"...","details":{...}}`（`details` 可选）；查询接口不返回用户输入、模型输出正文或密文。

历史消息分页响应：`{"items":[{"messageId":"...","runId":"...","role":"USER|ASSISTANT","content":"解密后的正文","contentType":"text","metadataJson":null,"createdAt":1700000000000}],"nextBefore":"1700000000000:msg-id"}`，按创建时间倒序，`nextBefore=null` 表示没有更早消息。

#### 3.2 SSE 事件契约

```text
id:0:1
event:content
data:{"type":"CONTENT","runId":"...","delta":"模型输出增量"}

id:0:2
event:run_completed
data:{"type":"RUN_COMPLETED","runId":"...","status":"COMPLETED","outputMessageId":"..."}

: heartbeat
```

- `id` 直接使用事件记录的 `{partition}:{offset}`（partition 由 `runId` 哈希确定，不维护额外 `seq`）；`event` 取事件类型线名：`run_started`、`thinking`、`content`、`tool_start`、`tool_end`、`run_completed`、`run_failed`、`run_cancelled`；`data` 为 `RunEvent` JSON。
- 连续 `content`/`thinking` 增量由发布器按 `demo.run.event-coalesce-window` 与 `demo.run.event-coalesce-max-chars` 聚合后再写入事件日志，其他类型事件立即写入。
- 续流优先读取 `Last-Event-ID` 请求头，兼容 `?lastEventId=` 查询参数（原生 `EventSource` 无法自定义请求头）；游标格式非法、分区不一致或超出水位返回 `400 INVALID_EVENT_CURSOR`；游标早于分区最早可用 offset（已超过保留窗口）返回 `410 EVENT_CURSOR_EXPIRED`，即使 run 已终态也同样返回 `410`，客户端应改查 `GET /api/chat/runs/{runId}` 或历史消息，不静默漏事件。
- 无游标且 run 仍活跃：从分区最早可用 offset 开始按 `runId` 过滤读取并 tail；无游标且 run 已终态：直接按当前水位补发一条合成终态事件，不回放历史增量。
- 心跳为 SSE 注释行 `: heartbeat`（无 `id`、不写入事件日志、不更新客户端 `Last-Event-ID`），间隔 `demo.run.sse-heartbeat`（默认 15s，配置 `0` 关闭）。
- 空闲时按 `demo.run.sse-idle-db-check`（默认 5s）核对数据库 run 状态；若数据库已终态但事件流未收到终态事件（覆盖 DB 提交后、事件写入前崩溃的窗口），补发一条合成终态事件后结束流。
- 流开始前错误（`400/401/404/410/503`）走普通 HTTP JSON；流开始后读取异常转 `run_failed` 事件并结束，不暴露底层堆栈。客户端断开只取消事件订阅，**不改变 run 状态**；停止生成必须调用独立 cancel 接口。

```bash
# 断线续流示例：请求头 Last-Event-ID 优先于 lastEventId 查询参数
curl -N http://localhost:8081/api/chat/runs/<runId>/stream \
  -H 'Accept: text/event-stream' \
  -H 'Last-Event-ID: 0:12' \
  -H 'X-API-Key: <api-key>'
```

#### 3.3 EventSource 与 fetch streaming 的鉴权差异

启用鉴权后（`demo.auth.enabled=true`），`/api/chat/**` 属于受保护路径，支持 `Authorization: Bearer <key>` 或 `X-API-Key: <key>`。原生 `EventSource` **无法自定义请求头**，因此存在两种接入方式：

1. **推荐：`fetch` + `ReadableStream`（或 `@microsoft/fetch-event-source`）**，可同时携带鉴权头与 `Last-Event-ID`，也不会把密钥放进 URL：

```javascript
let lastEventId = null;
async function openStream(runId) {
  const headers = { Accept: 'text/event-stream', 'X-API-Key': '<api-key>' };
  if (lastEventId) headers['Last-Event-ID'] = lastEventId;
  const resp = await fetch(`/api/chat/runs/${runId}/stream`, { headers });
  if (!resp.ok) {
    // 流开始前错误为普通 HTTP JSON（401/404/410 等），按 resp.json() 处理
    throw new Error(`HTTP ${resp.status}`);
  }
  const reader = resp.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += value;
    let index;
    while ((index = buffer.indexOf('\n\n')) >= 0) {
      const frame = buffer.slice(0, index);
      buffer = buffer.slice(index + 2);
      let event = 'message';
      let data = [];
      for (const line of frame.split('\n')) {
        if (line.startsWith('id:')) lastEventId = line.slice(3).trim();
        else if (line.startsWith('event:')) event = line.slice(6).trim();
        else if (line.startsWith('data:')) data.push(line.slice(5).trim());
        // 以 ':' 开头的心跳注释行直接忽略
      }
      if (data.length) handleEvent(event, JSON.parse(data.join('\n')));
    }
  }
}
openStream(runId).catch(() => setTimeout(() => openStream(runId), 1000));
```

2. **原生 `EventSource`** 仅适合由网关/会话 Cookie 完成认证的场景；可在 URL 上使用 `?lastEventId=0:12` 续流。
   **不要**把长期 API Key 拼进查询参数（会进入代理/访问日志与浏览器历史），也不要用 `EventSource` 直接依赖自定义 `Authorization` 头。

#### 3.4 反向代理与网关注意事项

SSE 需要保持长连接并逐帧下发，部署时需关闭响应缓冲与压缩，并保证读超时长于心跳周期：

- 响应已带 `Cache-Control: no-cache` 与 `X-Accel-Buffering: no`；Nginx 仍建议显式配置：`proxy_http_version 1.1; proxy_buffering off; proxy_cache off; gzip off; proxy_read_timeout 3600s;`（`proxy_read_timeout` 需大于 `demo.run.sse-heartbeat`，如启用空闲 DB 兜底也应大于其周期）。
- 云网关/CDN/负载均衡关闭对 `text/event-stream` 的响应缓冲、压缩和缓存；不要把 `Content-Encoding: gzip` 应用于 SSE。
- 代理或网关注销连接/超时前，客户端可用 `Last-Event-ID` 自动续流；流完整结束后客户端仍应保存 `lastEventId`，但 run 已终态后事件可能过期，过期时返回 `410` 应改查状态/历史消息。
- 若代理限制单连接最长时长，应确保超过 `demo.run.run-timeout` 或配合心跳空闲回收与断线续流。

#### 3.5 配置项总表

除 `spring.kafka.*` 外，异步 run 相关配置均在 `RunProperties`（前缀 `demo.run`）与 `RetentionProperties`（前缀 `demo.retention`）中声明，默认值也写在 `application.yml`：

| 配置项 | 默认值 | 说明 |
| - | - | - |
| `demo.run.role` | `all` | 运行角色：`all` / `api` / `worker` |
| `demo.run.queue` | `kafka` | 命令队列实现：`kafka` / `memory`（`memory` 仅本地/测试） |
| `demo.run.event-log` | `kafka` | 事件日志实现：`kafka` / `memory`（`memory` 仅本地/测试） |
| `demo.run.default-user-id` | `local-user` | 鉴权关闭时的默认用户 |
| `demo.run.max-active-per-user` | `2` | 单用户活跃 run 上限 |
| `demo.run.create-rate-limit-per-minute` | `30` | 单用户每分钟创建 run 上限 |
| `demo.run.max-input-chars` | `8000` | 单次输入字符上限 |
| `demo.run.max-attempts` | `3` | run 最大尝试次数（含首次） |
| `demo.run.run-timeout` | `30m` | 单 run 最大执行时长，超时落 `FAILED / RUN_TIMEOUT` |
| `demo.run.lease-duration` | `60s` | Worker 租约时长 |
| `demo.run.lease-renew-interval` | `15s` | 租约续租间隔 |
| `demo.run.reaper-interval` | `15s` | Reaper 对账扫描周期 |
| `demo.run.queued-stale-threshold` | `30s` | `QUEUED` 滞留重发命令阈值 |
| `demo.run.shutdown-grace` | `20s` | Worker 优雅下线等待窗口；超时释放租约回 `QUEUED` 且不写终态 |
| `demo.run.sse-heartbeat` | `15s` | SSE 心跳间隔；`0` 关闭 |
| `demo.run.sse-idle-db-check` | `5s` | SSE 空闲数据库终态兜底检查间隔；`0` 关闭 |
| `demo.run.event-coalesce-window` | `80ms` | `content`/`thinking` 聚合时间窗口 |
| `demo.run.event-coalesce-max-chars` | `512` | 增量聚合字符阈值，达到即写入 |
| `demo.run.memory-queue-capacity` | `1000` | 内存队列容量（`queue=memory`） |
| `demo.run.memory-event-max-events` | `10000` | 内存事件日志最大事件数（`event-log=memory`） |
| `demo.run.memory-event-retention` | `2h` | 内存事件日志保留窗口（`event-log=memory`） |
| `demo.run.kafka.commands-topic` | `agent.runs.commands` | 任务命令 Topic |
| `demo.run.kafka.events-topic` | `agent.runs.events` | 事件日志 Topic |
| `demo.run.kafka.dlt-topic` | `agent.runs.commands.dlt` | 非法命令死信 Topic |
| `demo.run.kafka.consumer-group-id` | `agent-run-worker` | 命令消费组 |
| `demo.run.kafka.topic-partitions` | `6` | 新建 Topic 分区数 |
| `demo.run.kafka.topic-replicas` | `1` | 新建 Topic 副本数（本地 1；生产必须 ≥3） |
| `demo.run.kafka.commands-retention` | `7d` | 命令 Topic 保留时间 |
| `demo.run.kafka.events-retention` | `2h` | 事件 Topic 保留时间，需覆盖断线续流窗口 |
| `demo.run.kafka.dlt-retention` | `14d` | 死信 Topic 保留时间 |
| `demo.run.kafka.produce-timeout` | `10s` | 生产等待元数据/确认超时 |
| `demo.run.kafka.consumer-concurrency` | `2` | 单 Worker 消费并发数 |
| `demo.run.kafka.max-poll-records` | `1` | 单次拉取命令数 |
| `demo.run.kafka.auto-create-topics` | `true` | 是否由应用创建 Topic（生产建议关闭，由运维预创建） |
| `demo.run.kafka.topic-cleanup-policy-compact-delete` | `false` | 是否使用 `compact,delete` 清理策略 |
| `demo.retention.enabled` | `false` | 会话数据保留清理开关 |
| `demo.retention.cron` | `0 30 3 * * *` | 清理调度 cron |
| `demo.retention.message-days` | `90` | 消息保留天数 |
| `demo.retention.run-days` | `30` | 终态 run 保留天数 |
| `demo.retention.batch-size` | `500` | 单批删除条数 |

`spring.kafka.producer.*` 默认 `acks=all`、`retries=5`、`enable.idempotence=true`、`compression.type=lz4`；
`spring.kafka.consumer.enable-auto-commit=false`、`auto-offset-reset=earliest`，Kafka 队列消费端使用独立消费者并手动提交 offset。
`demo.retention.enabled=true` 后清理任务仅删除早于保留期的消息与终态 run，绝不删除 `QUEUED` / `RUNNING`；`db/schema-mysql.sql` 同步维护。

#### 3.6 Kafka 生产部署注意事项

- 本地 Docker Compose 仅为单节点 KRaft（副本数 1），仅用于开发/验证；生产要求 Kafka 集群 ≥ 3 broker、Topic 副本数 ≥ 3、`min.insync.replicas=2`、`unclean.leader.election.enable=false`，保持生产端 `acks=all` 与幂等生产者开启。
- 生产环境关闭 broker 自动建 Topic（`auto.create.topics.enable=false`）并设置 `demo.run.kafka.auto-create-topics=false`，由运维按分区数、副本数、保留时间与清理策略预创建命令/事件/死信 Topic。
- Topic 语义：命令 Topic key=`sessionId`（持久任务投递，重复命令由 DB CAS 幂等去重，非法/无法反序列化命令进入 DLT）；事件 Topic key=`runId`（按 `{partition}:{offset}` 重放续流）；事件保留时间应覆盖典型 run 时长与客户端断线重连窗口，事件过期后 SSE 返回 `410`，结果从数据库查询。
- 消费 lag、生产失败、重试次数、DLT 数量与 SSE 活跃连接数应接入监控；Kafka SASL/SSL 认证、ACL 与密钥只从环境变量/密钥管理注入，禁止提交到仓库或写入 `.env.example`。
- 多实例：`api` 角色负责 HTTP/SSE 与入队，`worker` 角色负责消费命令、租约执行与 Reaper；共享 Kafka 与共享数据库（跨主机多实例应切换 MySQL/PostgreSQL，SQLite 本地文件仅适合单机验证）。租约由数据库 CAS + `attempt` fencing 保证，Reaper 按数据库事实源回收过期租约并重发滞留 `QUEUED` 命令。

### 4. 聊天页面

内置一套零构建的聊天页面，源码位于 `starter/src/main/resources/static/`（`chat.html` / `chat.css` / `chat.js`），
随应用一起打包，**无需 Node、无需单独部署前端**。`ChatPageController` 把 `/chat` 映射到 `static/chat.html`，
根路径 `/` 重定向到 `/chat`。

| 聊天页面（浅色桌面端） | 聊天页面（深色桌面端） |
| - | - |
| ![聊天页面（浅色桌面端）](docs/images/chat-light-desktop.jpg) | ![聊天页面（深色桌面端）](docs/images/chat-dark-desktop.jpg) |

移动端截图见顶部「界面预览」。

页面能力：

- **视觉与动效**：极光光晕 + 细网格 + 噪点背景、玻璃拟态侧栏与输入区、统一线性图标与品牌符号；遵循 Chrome Modern Web Guidance（对比度、`prefers-reduced-motion`、`:has()`、CSS 嵌套、`@starting-style`、原生 `<dialog>`、焦点可见性与跳过导航链接），零外部依赖、离线可用；
- 左侧会话列表：分页加载会话（标题取该会话首条用户消息）、搜索过滤、新建对话、删除会话（存在活跃 run 时提示先取消）；
- 右侧消息流：用户气泡、助手回答（Markdown 渲染）、思考过程折叠面板、工具调用步骤列表（运行中/成功/失败态与耗时）、复制回答（复制后短暂显示「已复制」）；
- **欢迎区**：空会话展示品牌符号、引导文案与快捷提示词（点击填入输入框）；
- **思考过程（默认折叠）**：展开后可见一次 ReAct 循环的全部注入内容——提示词注入（系统提示词 / 运行时 hint）、
  每次模型调用的历史消息注入与可用工具清单、工具调用的入参与结果增量；
- **中断续传**：流式输出期间仍可发送——直接发送则进入队列，当前 run 结束后自动发出；
  点「中断并发送」则先取消当前 run、等待终态后立即发送新消息；
- **token 底栏**：页面底部实时显示分部分 token 消耗（输入 / 输出 / 缓存命中 / 缓存写入 / 推理 / 工具提示 / 合计）与模型调用次数，
  后端同时打印 `[token] 模型调用用量` 与 `[token] run 汇总` 日志；
- **附件**：支持 **粘贴图片/文件**、**拖拽到对话框**、点「附件」选择文件；上传后在输入框上方以缩略图（图片）或文件卡片展示，可逐个移除；发送后图片直接显示在用户气泡中，历史消息同样带附件。图片以多模态 `ImageBlock` 进入模型输入，文本类附件截断内联，其余类型只给名称/类型/大小说明；
- **工具确认（HITL）**：权限决策为 ASK 的工具（演示模板里是 `execute` shell 与 `delete_note`）不会直接执行，
  Agent 暂停并推送 `confirm_required` 事件，页面弹出确认卡片（工具名 + 入参 + 允许 / 拒绝）；
  决定通过 `POST /api/chat/runs` 的 `confirmations` 提交后恢复执行。刷新或切换会话会按
  `GET /api/chat/sessions/{sessionId}/pending-confirmations` 还原卡片；待确认期间发普通消息会得到明确的
  `CONFIRMATION_REQUIRED` 提示而不会崩溃。暂停状态持久化在 `agentscope_sessions`，重启后依然有效；
- **权限档位**：输入框工具栏的「权限」下拉支持 6 档（**默认询问 / 自动编辑 / 无需询问 / 只读探索 / 无人值守 / 完全访问**），按会话持久化、下一次 run 生效；
  「自动编辑」自动允许工作目录内文件修改，「只读探索」允许读取并拒绝写入/命令，「无人值守」把需要确认的操作直接拒绝；
  「无需询问」保留禁止规则与工具内置安全检查，「完全访问」连禁止规则也放行（工具内置安全检查仍不可绕过）；切换档位不会隐式处理已经待确认的调用；
- 流式链路：`POST /api/chat/runs` 创建 run 后，用 `fetch` + `ReadableStream` 订阅 `GET /api/chat/runs/{runId}/stream`，
  消费 `run_started` / `thinking` / `content` / `prompt` / `context` / `tool_start` / `tool_args` / `tool_result` /
  `tool_end` / `usage` / `confirm_required` / `external_execution_required` / `run_completed` / `run_failed` / `run_cancelled` 事件，
  支持「停止生成」（`POST /api/chat/runs/{runId}/cancel`）与断线续流（`Last-Event-ID` 头 + `?lastEventId=` 兜底）；
- 历史回放：切换会话时用 `GET /api/chat/sessions/{sessionId}/messages` 游标分页加载历史消息；
- **主题与响应式**：通过 `color-scheme: light dark` 与 CSS `light-dark()` 自动跟随系统浅色 / 深色，不提供手动切换按钮；窄屏自动折叠侧栏，支持遮罩点击、`Esc` 关闭与焦点管理；
- **静态资源版本与缓存**：页面引用带 `?v=` 版本参数的 `chat.css` / `chat.js`；服务端对静态资源统一返回 `Cache-Control: no-cache`（`spring.web.resources.cache.cachecontrol.no-cache=true`），浏览器每次回源校验，避免 HTML 已更新而 CSS/JS 仍命中旧缓存。

鉴权说明：页面与静态资源已加入 `demo.auth.public-paths`（浏览器加载页面时无法携带 API Key），
页面发起的 `/api/**` 请求仍按需附加 `X-API-Key`；鉴权关闭时使用 `demo.run.default-user-id` 作为本地默认用户。
若开启鉴权（`demo.auth.enabled=true`），接口返回 `401` 时页面会弹出「需要身份凭据」对话框，
填写 API Key（对应 `demo.auth.api-key`）后仅保存在本机浏览器 `localStorage`，随后自动重试。

#### 附件上传与存储策略

附件先上传、再随 run 引用，字节**不入库**：

```bash
# 上传（multipart，字段名 file）
curl -X POST http://localhost:8081/api/chat/attachments -F "file=@./screenshot.png;type=image/png"
# → 201 {"id":"...","name":"screenshot.png","mediaType":"image/png","size":12345,"url":"/api/chat/attachments/..."}

# 创建 run 时携带（可只发附件，input 留空）
curl -X POST http://localhost:8081/api/chat/runs -H 'Content-Type: application/json' \
  -d '{"sessionId":"<sid>","input":"请描述这张图片","attachmentIds":["<id>"]}'
```

配置（`demo.attachment.*`）：

| 配置项 | 默认值 | 说明 |
| - | - | - |
| `enabled` | `true` | 是否启用附件上传 |
| `storage` | `local` | 存储策略名；未匹配到策略时启动即失败 |
| `local-dir` | `.agentscope/uploads` | 本地策略根目录，按 `{yyyy-MM-dd}/{attachmentId}{ext}` 落盘 |
| `max-file-size` | `10MB` | 单文件上限，超限返回 400 |
| `max-files-per-message` | `6` | 单条消息附件数上限，超限返回 400 |
| `inline-text-max-chars` | `20000` | 文本类附件内联进模型输入的截断长度 |
| `oss.endpoint` / `oss.bucket` / `oss.prefix` | 空 / 空 / `attachments` | `storage=oss` 时的 OSS 端点、Bucket 与对象前缀 |
| `oss.access-key-id` / `oss.access-key-secret` / `oss.security-token` | 空 | OSS 凭据，只从环境变量或 `application-local.yml` 注入 |

模型输入映射：图片 → `ImageBlock(Base64)`；文本类（`text/*`、JSON/XML/YAML/CSV…）→ 截断后内联；
其余类型（PDF、Office、压缩包…）→ 只给名称/类型/大小说明。

**扩展存储策略**：实现 `org.example.scaffold.attachment.AttachmentStorage` 并注册为 Spring Bean，
再把 `demo.attachment.storage` 指向该策略名即可（对象存储、NAS、加密落盘等），
上传 / 预览 / run 解析 / 删除等调用方无需改动。

> 鉴权开启时（`demo.auth.enabled=true`），历史消息中的图片由前端通过 `fetch` 携带 `X-API-Key` 拉取后生成
> `blob:` URL 展示（`<img src>` 无法携带自定义请求头）；输入区缩略图使用本地 `objectURL`，不受影响。
> 附件存储可切换为阿里云 OSS（`demo.attachment.storage=oss`），元数据仍保存在本地数据库表。

### 5. 管理后台

入口 <http://localhost:8081/admin>（聊天页面右上角也有入口），源码位于 `starter/src/main/resources/static/admin.*`，
同样零构建、随应用打包。**必须先配置密码**，否则所有 `/api/admin/**` 返回 `403`：

```bash
export DEMO_ADMIN_PASSWORD='your-password'      # 或在 application-local.yml 配置 demo.admin.password
```

登录后签发内存令牌（8 小时有效，应用重启后需重新登录），后续请求带 `X-Admin-Token` 头。

| 管理后台登录页（浅色） | 管理后台模型配置（深色） |
| - | - |
| ![管理后台登录页（浅色）](docs/images/admin-login-light.jpg) | ![管理后台模型配置（深色）](docs/images/admin-model-dark.jpg) |

界面与聊天页面共用同一套设计语言与设计令牌（极光 + 细网格 + 噪点背景、玻璃拟态、线性图标、统一品牌符号），同样通过 `color-scheme: light dark` 与 `light-dark()` 自动跟随系统浅色 / 深色，不提供手动切换；窄屏导航横向滚动并自动居中当前模块。页面引用带 `?v=` 版本参数的 `admin.css` / `admin.js`，静态资源同样使用 `Cache-Control: no-cache`。

| 模块 | 能力 |
| - | - |
| 模型配置 | 查看 / 切换 provider、模型、base-url、API Key（只回显脱敏值），立即热切换 |
| 系统提示词 | 数据库覆盖系统提示词；「恢复默认」删除覆盖并回退 `demo.agent.system-prompt` |
| 会话管理 | 跨用户会话列表、删除会话（同时清理消息与 run 记录） |
| 对话历史 | 查看任意会话的消息（正文解密失败时降级为占位文案） |
| 用户权限 | 查看与更新权限模式、规则 |
| 压缩策略 | 上下文压缩开关与触发 / 保留条数 |
| 技能挂载 | 内置技能按名称启停；**自定义技能**（名称 + 描述 + Markdown 正文）增删改查 |
| 工具设置 | 内置工具按名称启停；**自定义 HTTP 工具**（方法 / URL 模板 / 请求头 / 入参 Schema / 超时）增删改查 |
| 审计日志 | 只读 `logs/agent.log` 尾部 N 行，支持关键字过滤 |
| 指标监控 | JVM 指标 + run 统计 + Micrometer meters |

**生效时机**：所有覆盖项与自定义工具 / 技能都在每次创建 Agent 时从数据库读取，
因此**保存后下一次 run 即生效**，无需重启；正在执行的 run 不受影响。

**自定义工具安全边界**：固定为「URL 模板渲染 + 一次 HTTP 调用」，不执行任何动态代码；
URL 仅支持 http/https，工具名不得与内置工具重名，入参 Schema 必须 `type=object`，
响应超 10000 字符截断，非 2xx / 超时 / 网络异常以错误结果回给模型而不中断 run。

主要接口：

| 方法 | 路径 | 说明 |
| - | - | - |
| `POST` | `/api/admin/login` | 密码换令牌（放行） |
| `GET` | `/api/admin/session` | 是否已配置密码 / 是否已登录（放行） |
| `POST` | `/api/admin/logout` | 注销令牌 |
| `GET/PUT/DELETE` | `/api/admin/model/config` | 模型配置查询 / 更新 / 清除 |
| `POST` | `/api/admin/model/config/refresh` | 外部改库后刷新本节点 |
| `GET/PUT` | `/api/admin/agent/config` | 系统提示词、压缩策略、内置工具与技能启停 |
| `GET/POST` | `/api/admin/custom-tools`、`/api/admin/custom-skills` | 自定义工具 / 技能列表与新增 |
| `PUT/DELETE` | `/api/admin/custom-tools/{name}`、`/api/admin/custom-skills/{name}` | 更新与删除 |
| `GET/DELETE` | `/api/admin/sessions`、`/api/admin/sessions/{id}`、`/api/admin/sessions/{id}/messages` | 会话与历史 |
| `GET/PUT` | `/api/admin/permissions` | 权限 |
| `GET` | `/api/admin/audit/logs?lines=&keyword=` | 审计日志 |
| `GET` | `/api/admin/metrics` | 指标 |

### 6. 扩展能力与生产化配置

脚手架在保持默认行为不变的前提下，补齐了 AgentScope Java 2.0.5 的官方扩展与生产化能力；所有能力默认关闭或保持兼容默认值，按需在 `application.yml` / 环境变量中开启。

#### 6.1 官方扩展

| 能力 | 配置前缀 | 说明 |
| - | - | - |
| MCP 工具 | `demo.agent.mcp.*` | 支持 `stdio` / `sse` / `streamable-http`，由 Harness 管理连接生命周期；支持 allow/deny/strict-allow、工具过滤与注册监听 |
| RAG 知识库 | `demo.agent.rag.*` | `provider=simple`（内存向量库 + DashScope/OpenAI Embedding）或 `bailian`；`mode=tool` 暴露检索工具，`mode=auto` 每次调用前自动检索注入上下文；可选启动目录导入 |
| Mem0 长期记忆 | `demo.agent.long-term-memory.*` | 应用层基于 `Mem0Client` 集成，按 userId 有界缓存存储实例；`mode=record/retrieve/both`，调用前检索注入、结束后记录对话 |
| 沙箱与文件系统 | `demo.agent.filesystem.*` | 支持 `local` / `docker` / `kubernetes` / `e2b` / `daytona` / `agentrun` / `remote`；统一 `isolation-scope`（默认 `USER` 多租户分桶）；兼容旧 `demo.agent.sandbox-enabled` |
| 技能市场 | `demo.agent.skills.market.*` | 支持 Git / MySQL / PostgreSQL 官方技能仓库；数据库仓库不自动建表，需先执行 `db/schema-skill-mysql.sql` 或 `db/schema-skill-postgresql.sql` |
| 技能自学习与整理 | `demo.agent.skills.learning.*` | 技能管理工具、晋升门禁（`reject-all` / `local`）、环境/灰度/白名单过滤；后台整理由长生命周期维护 Agent 承载 |
| 外部渠道 | `demo.channel.*` | 支持飞书 / 钉钉 / GitHub / GitLab / 企业微信；回调路径 `/api/channels/**` 默认放行（渠道自身验签），启用后由 `GatewayBootstrap` 启动网关 |

#### 6.2 SDK 核心能力

| 能力 | 入口 / 配置 | 说明 |
| - | - | - |
| 结构化输出 | `POST /api/chat/structured` | 请求体 `{sessionId, input, schema}`，按 JSON Schema 同步返回 `{runId, replyId, data}`；不进入异步 run 队列与历史消息表 |
| 模型回退 | `demo.model.fallback.*` | 主模型重试失败后由官方 `fallbackModel` 自动切换；备用模型启动期校验，失败快速失败 |
| 多模态消息 | 附件上传 + `attachmentIds` | 图片 → `ImageBlock(Base64)`，音频/视频 → `DataBlock(Base64)`，文本类截断内联 |
| 工具组 | `demo.agent.tool-groups.*` | 按组激活工具，支持 `META` / `SKILL` 组；启用后自动注册 meta 工具 `reset_equipped_tools` |
| 请求级工具 | `POST /api/chat/runs` 的 `requestTools` | 单次请求携带工具 Schema，经 `RequestToolProvider` 与 `RuntimeContext` 注入，仅本次 run 生效 |
| 外部执行工具 | `demo.agent.external-tools.enabled=true` | 示例工具 `external_sync` 调用后暂停并推送 `external_execution_required`；下一次请求通过 `externalExecutions` 回填结果恢复 |
| 内置中间件 | `demo.agent.middleware.final-answer-filter-enabled` | 按配置启用官方最终答案过滤中间件 |
| 6 档权限模式 | `GET/PUT /api/chat/sessions/{sessionId}/permission-level` | `ask` / `accept_edits` / `auto` / `explore` / `dont_ask` / `full` |
| Redis 会话与分布式存储 | `agentscope.redis.*` / `agentscope.distributed.*` / `agentscope.state.store=redis` | 共享 `JedisPooled`；支持 Redis 会话状态存储与 `RedisDistributedStore`；`demo.run.rate-limit-backend=redis` 启用多节点滑动窗口限流 |
| 多租户隔离 | `demo.agent.filesystem.isolation-scope=USER` | 工作区按用户分桶；`remote` 模式依赖分布式存储，`kubernetes` 模式要求 `warm-pool-name` |

#### 6.3 工程化能力

- **Redis 限流**：`docker-compose.yml` 内置 Redis 服务与健康检查；`scripts/dev-up.sh` 等待 Kafka 与 Redis 就绪；`demo.run.rate-limit-backend=redis` 使用 Lua ZSET 滑动窗口，多节点共享配额（需节点时钟同步）。
- **模型配置多节点广播**：`demo.model.broadcast.enabled=true` 时通过 Kafka 专用 Topic 广播 `SAVE/CLEAR/REFRESH` 轻量事件（不含密钥），各节点使用唯一 consumer group 消费后重读数据库刷新本地模型。
- **可观测性**：`demo.observability.otel.enabled=true` 启用 OTLP HTTP 导出（`service-name` / `timeout` 可配）；`demo.observability.metrics.prometheus-enabled=true` 注册 `PrometheusMeterRegistry`，配合 Actuator 暴露 `/actuator/prometheus`。
- **OSS 附件存储**：`demo.attachment.storage=oss` 使用阿里云 OSS SDK 存取删，对象 key 为 `{prefix}/{yyyy-MM-dd}/{attachmentId}{ext}`；凭据只从环境变量或本地忽略文件注入。
- **新增接口**：`POST /api/chat/structured`、`GET /api/chat/sessions/{sessionId}/pending-external-executions`；`POST /api/chat/runs` 新增可选字段 `requestTools` 与 `externalExecutions`。

## 目录结构

```text
starter/src/main/java/org/example
├── App.java                                      # @SpringBootApplication 启动类
├── scaffold/                                     # 脚手架层：Agent 装配 + 通用能力（工具等为示例实现）
│   ├── common/crypto/
│   │   └── SensitiveTextCipher.java              # 通用敏感文本 AES-256-GCM 加解密（ENC1: 密文，不依赖业务模型）
│   ├── config/
│   │   └── AgentConfiguration.java               # Tool / Middleware / HarnessAgent 装配
│   ├── controller/
│   │   └── model/
│   │       ├── dto/ModelConfigResponse.java      # HTTP 响应 DTO（脱敏 API Key）
│   │       └── ModelConfigController.java        # 模型配置管理 HTTP 接口（查询 / 更新 / 删除 / 刷新）
│   ├── model/
│   │   ├── config/
│   │   │   ├── ModelConfiguration.java           # 模型存储 / 加密 / Provider / ReloadableModel / 配置服务装配
│   │   │   └── ModelConfig.java                  # 已解析生效的模型配置（来源 DATABASE / PROPERTIES）
│   │   ├── service/
│   │   │   ├── ModelConfigInput.java             # 配置服务入参（管理端 / CLI 共用）
│   │   │   └── ModelConfigService.java           # 启动加载 / 字段继承 / 校验 / 保存 / 热刷新
│   │   ├── persistence/
│   │   │   ├── StoredModelConfig.java            # 模型配置表行对象
│   │   │   ├── ModelConfigSql.java               # 模型配置表 SQL 集中定义（? 占位符）
│   │   │   ├── ModelConfigStore.java             # 模型配置持久化接口（单条默认配置）
│   │   │   └── JdbcModelConfigStore.java         # 模型配置表 JDBC 实现（JdbcTemplate + 事务，启动校验表存在）
│   │   ├── provider/
│   │   │   ├── ModelStrategy.java                # 厂商标识、特有校验与客户端构建策略
│   │   │   ├── DashScopeModelStrategy.java       # 百炼客户端构建策略
│   │   │   ├── OpenAiModelStrategy.java          # OpenAI 兼容客户端构建策略与 base-url 校验
│   │   │   └── ModelProvider.java                # 策略注册表 + 节点内 Model 缓存（不序列化到分布式缓存）
│   │   └── runtime/ReloadableModel.java          # 可原子替换底层 Model 的委托，供 HarnessAgent 长期持有
│   ├── properties/
│   │   ├── AgentProperties.java                  # @ConfigurationProperties("demo.agent")
│   │   ├── AgentStateProperties.java             # @ConfigurationProperties("agentscope.state")
│   │   ├── ModelProperties.java                  # @ConfigurationProperties("demo.model") 兜底模型配置
│   │   └── ModelCryptoProperties.java            # @ConfigurationProperties("agentscope.model.crypto")
│   ├── component/
│   │   ├── tools/WorkspaceTools.java             # 示例工具（注解式）：时间 / 计算器 / 保存笔记
│   │   ├── tools/DeleteNoteTool.java             # 示例工具（ToolBase）：删除笔记 + 内置权限检查
│   │   ├── AuditLogMiddleware.java               # 审计日志中间件（5 个钩子）
│   │   ├── StopOnAllDeniedMiddleware.java        # 全部工具被拒绝时停止循环
│   │   └── EventPrinter.java                     # AgentEvent 流式事件渲染 + HITL 事件收集
│   ├── persistence/
│   │   ├── config/PersistenceConfiguration.java  # DataSource / AgentStateStore / PermissionStateStore 装配
│   │   ├── PermissionSql.java                    # 权限表 SQL 集中定义（全部使用 ? 占位符）
│   │   ├── PermissionStateStore.java             # 权限状态持久化接口（按 userId + sessionId）
│   │   ├── JdbcPermissionStateStore.java         # 权限表 JDBC 实现（启动校验表存在，不建表）
│   │   └── PermissionAwareAgentStateStore.java   # AgentStateStore 装饰器：新会话注入默认权限、权限变更落库
│   ├── state/
│   │   └── TrimmingAgentStateStore.java          # AgentStateStore 装饰器：落库前裁剪上下文
│   └── workspace/WorkspaceInitializer.java       # 工作区准备钩子（Agent 构建前调用，生产可提前准备）
└── demo/                                         # 演示初始化与演示运行内容（生产环境可删除）
    ├── init/
    │   ├── DemoPermissionPolicy.java             # 示例默认权限规则模板
    │   ├── DemoPermissionConfiguration.java      # 注册默认 PermissionContextState Bean
    │   └── DemoWorkspaceInitializer.java         # 启动时从 workspace-template 复制示例工作区文件（幂等）
    ├── channel/ChannelDemo.java                  # ChatUiChannel / SendOptions 演示
    └── runner/AgentDemoRunner.java               # ApplicationRunner：概览 / 引导演示 / 交互对话 / HITL 确认
```

异步 Run / SSE / Kafka / 可观测性相关新增结构（位于 `scaffold` 层）：

```text
scaffold/
├── admin/                        # AdminTokenService、AdminConfigService、AdminQueryService、AdminRegistryService、AdminAuthWebFilter
├── attachment/                   # AttachmentStorage、本地 / OSS 存储策略与附件服务
├── auth/                         # AuthConfiguration、AuthWebFilter、ApiKeyIdentityProvider、RequestIdentity
├── chat/
│   ├── config/RunConfiguration.java          # Run 业务服务、Worker、Reaper、发布器、SSE 服务装配（按 role 条件）
│   ├── event/                                # RunEvent/RunEventType/EventCoordinate、事件日志接口、聚合发布器
│   ├── memory/                               # InMemoryRunQueue、InMemoryRunEventLog（仅本地/测试）
│   ├── queue/                                # RunQueue、RunCommand、处理器与不可用异常
│   ├── run/                                  # ChatRunService、RunStatus、RunStateMachine
│   ├── session/                              # ChatSessionService、SessionConfiguration、SessionRetentionService、RetentionConfiguration
│   ├── sse/RunSseService.java                # SSE 游标校验、重放 + tail、心跳、终态兜底
│   └── worker/                               # RunWorker、RunLeaseManager、RunReaper、WorkerLifecycle
├── kafka/                        # KafkaConfiguration、KafkaRunQueue、KafkaRunEventLog、Topic/分区/初始化
├── controller/
│   ├── admin/                                # 管理后台接口（登录 / 模型 / 系统提示词 / 会话 / 权限 / 自定义工具与技能 / 审计 / 指标）
│   ├── advice/GlobalExceptionHandler.java    # 统一错误体 {code, message, traceId}
│   ├── chat/ChatRunController.java           # Run API / SSE / 取消 / 历史消息
│   ├── chat/ChatSessionController.java       # 会话列表 / 新建 / 删除
│   ├── chat/ChatPageController.java          # 聊天页面入口（/chat → static/chat.html，/ 重定向）
│   ├── chat/dto/                             # HTTP 请求/响应 DTO
│   └── identity/IdentityController.java      # 当前用户信息（/api/me）
├── observability/                # TraceFilter、RunMetrics、Micrometer/OTel 装配
├── persistence/
│   ├── config/                   # 数据源与启动校验（缺表快速失败）
│   ├── message/                  # ConversationMessage、JdbcConversationMessageStore、MessageSql
│   ├── run/                      # AgentRunRecord、JdbcAgentRunStore、AgentRunSql
│   └── session/                  # ChatSessionRecord、JdbcChatSessionStore、ChatSessionSql
├── runtime/                      # 契约 AgentRuntime/AgentRuntimeEvent、AgentEventMapper、DefaultAgentRuntime、AgentFactory
└── properties/                   # Agent/Run/Retention/Auth/Observability/Resilience/Compaction 等配置绑定
```

资源目录：

- `starter/src/main/resources/application.yml`：全部外部化配置（含 `demo.run.*` / `demo.retention.*` 默认值）
- `starter/src/main/resources/application-docker.yml`：docker profile 示例（仅覆盖 Kafka 地址与运行角色）
- `starter/src/main/resources/db/`：数据库初始化脚本（`schema-*.sql`）
- `starter/src/main/resources/workspace-template/`：工作区模板（AGENTS.md、MEMORY.md、knowledge/、skills/、subagents/、tools.json）
- `starter/src/main/resources/skills/`：classpath 技能仓库示例
- `starter/src/main/resources/static/`：内置聊天页面（`chat.html` / `chat.css` / `chat.js`）与管理后台（`admin.html` / `admin.css` / `admin.js`），零构建随 jar 打包
- `docs/images/`：README 界面截图（聊天页面与管理后台）
- 仓库根 `docker-compose.yml`（仅 Kafka KRaft）、`.env.example`、`scripts/dev-up.sh`：本地依赖编排与启动脚本

## 组件与代码映射

| 能力 | 实现位置 | 说明 |
| - | - | - |
| 智能体 | `AgentConfiguration#harnessAgent` | `HarnessAgent.builder()` 装配，`destroyMethod = "close"` |
| 消息与事件 | `EventPrinter`、`AgentDemoRunner#printMessageDemo`、`streamWithHitl` | `Msg` / `ContentBlock` 与 `AgentEvent` 流式事件 |
| Middleware | `AuditLogMiddleware`、`StopOnAllDeniedMiddleware` | 5 个钩子：onAgent / onReasoning / onActing / onModelCall / onSystemPrompt |
| Model | `ModelConfiguration`（`ModelConfigService` + `ModelProvider` + `ReloadableModel`） | 数据库 `agentscope_model_config` 优先、`demo.model.*` 兜底；AES-GCM 加密 Key；启动加载 + 热刷新；无可用 Key 时进入离线说明模式 |
| Permission System | `DemoPermissionPolicy`（演示初始化）、`DeleteNoteTool#checkPermissions`、`JdbcPermissionStateStore` | 规则（ALLOW/ASK/DENY）+ 模式 + 工具内置检查 + HITL 确认；默认权限模板属于演示初始化，权限上下文按会话持久化 |
| Tool | `WorkspaceTools`（注解）、`DeleteNoteTool`（ToolBase） | 注册进 `Toolkit`，注解方式自动注入 `RuntimeContext` |
| 上下文与 AgentState | `RuntimeContext`、`JdbcAgentStateStore` + `TrimmingAgentStateStore` + `PermissionAwareAgentStateStore` | 按 `(userId, sessionId)` 隔离，AgentState 裁剪后持久化到 `agentscope_sessions` |
| Harness 架构 | `AgentConfiguration#harnessAgent` | Harness 在 ReAct 循环上叠加工作区 / 记忆 / 压缩 / 文件系统等能力 |
| 上下文压缩 | `CompactionConfig` + `ToolResultEvictionConfig` | 消息数超阈值摘要压缩；超大工具结果落盘并回填预览 |
| 工作区 Workspace | `WorkspaceInitializer` 钩子 + `DemoWorkspaceInitializer` + `workspace-template/` | 脚手架只定义“构建 Agent 前准备就绪”的时机；示例文件由演示初始化复制 |
| 记忆 Memory | `MemoryConfig` | 每日日志 `memory/YYYY-MM-DD.md` + 长期记忆 `MEMORY.md` |
| 文件系统 Filesystem | `LocalFilesystemSpec`（默认） | Overlay 语义 + `ROOTED` 路径限制 + 可配置 shell 超时 / 输出上限 |
| 沙箱 Sandbox | `DockerFilesystemSpec`（`sandbox-enabled=true`） | 容器内隔离执行文件操作与 shell，`IsolationScope.USER` |
| 子 Agent Subagent | `workspace-template/subagents/researcher.md`、`SubagentDeclaration` | 工作区声明 + 代码声明的 `reviewer` + 内置 `general-purpose` |
| 技能 Skill | `workspace-template/skills/weekly-report`、`resources/skills/code-explainer` | 工作区自动发现 + `ClasspathSkillRepository` |
| 计划模式 Plan Mode | `enablePlanMode()` / `enterPlanMode()` / `exitPlanMode()` | `plan_enter` / `plan_write` / `plan_exit` 与 `todo_write` |
| Channel | `ChannelDemo` | `agent.channel(ChatUiChannel.create())`、`SendOptions` |

## Spring 管理方式

所有组件均以 Bean 形式管理，便于未来替换或新增扩展模块：

- 模型：由 `ModelConfiguration` 统一装配：
  - `ModelConfigService` 在启动时读取数据库 `agentscope_model_config`（存在启用记录时优先，空字段继承 `demo.model.*`），无启用记录则整体回退 `demo.model.*`，完成校验、API Key 解密与模型初始化；
  - `ModelProvider` 通过 `ModelStrategy` 注册表选择厂商实现并缓存模型客户端：`provider=dashscope` 使用 `DashScopeChatModel`，`provider=openai` 使用 `OpenAIChatModel`（`base-url` 必填）；具体策略通过 `@Component` 自动扫描注册，`ModelConfiguration` 仅注入策略列表，新增厂商无需修改 `ModelConfiguration` 或 `ModelProvider`；
  - `ReloadableModel` 实现 `Model` 并作为唯一 `Model` Bean 注入 `HarnessAgent`；调用 `ModelConfigService#refresh()` 时原子替换底层模型，失败保留旧模型；
  - `SensitiveTextCipher`（`scaffold.common.crypto` 通用工具）使用 AES-256-GCM 加密数据库中的 API Key（`ENC1:` 前缀），日志与 `toString` 仅输出脱敏摘要；
  - `ModelConfigController`（`scaffold.controller.model`）提供 `/api/model/config` 查询 / 更新 / 删除 / 刷新接口，响应仅返回脱敏 Key。
- 多节点部署：`Model` 只在各节点进程内缓存，数据库配置是共享事实源；当前保存与 `/refresh` 接口只热刷新收到请求的节点，跨节点通知与本地测试方式见「1.4 多节点 `/refresh` 与 MQ 适配说明」。
- 工具：`WorkspaceTools`、`DeleteNoteTool` 为 Bean，注入到 `harnessAgent` 方法后注册进同一个 `Toolkit`。
- 中间件：`AuditLogMiddleware`、`StopOnAllDeniedMiddleware` 为 Bean，按需增删。
- 权限：`PermissionContextState` 默认权限模板由可选 Bean 提供，演示层由 `DemoPermissionConfiguration` + `DemoPermissionPolicy` 按 `demo.agent.permission-mode` 构建；脚手架层不内置任何演示规则，未提供该 Bean 时使用“空规则 + DEFAULT 模式”的中性模板。
- 状态与权限：`AgentStateStore` Bean 链为 `PermissionAwareAgentStateStore -> TrimmingAgentStateStore -> JdbcAgentStateStore`，与 `JdbcPermissionStateStore` 共用同一个 `DataSource`，默认落 SQLite。
- 工作区：`AgentConfiguration` 通过可选的 `WorkspaceInitializer` 钩子在构建 `HarnessAgent` 前准备工作区；演示层 `DemoWorkspaceInitializer` 在容器启动时即复制示例模板（已存在文件不覆盖），离线模式也能看到完整工作区；未提供钩子时脚手架只创建目录（生产环境通常已提前准备完备）。
- Harness 能力开关：`compaction-enabled`、`memory-enabled`、`plan-mode-enabled`、`skills-enabled`、`subagents-enabled`、`sandbox-enabled`。

## 数据库持久化（默认 SQLite，支持多数据库）

### 初始化与表结构

**建表语句不在 Java 代码中拼接**，统一维护在 `starter/src/main/resources/db/schema-*.sql`，由部署方在首次启动前执行（见上文「0.1 数据库初始化与备份」）。应用只负责校验表是否存在，缺失时快速失败。

| 表 | 维护方 | 内容 |
| - | - | - |
| `agentscope_sessions` | 官方 `JdbcAgentStateStore`（`agentscope-extensions-jdbc`） | AgentState 等状态 JSON，按 `(session_id, state_key, item_index)` 存储，带 `version` 列支持 CAS 乐观并发 |
| `agentscope_permission_state` | `JdbcPermissionStateStore` | 按 `(user_id, session_id)` 主键保存权限模式 `mode` 与完整 `PermissionContextState` JSON（规则 + 工作目录），`updated_at` 为更新时间戳（epoch 毫秒） |
| `agentscope_model_config` | `JdbcModelConfigStore` | 单条默认模型配置（固定 `id=1`）；空字段继承 `demo.model.*`，`api_key_encrypted` 仅存 `ENC1:` 前缀 AES-256-GCM 密文，`updated_at` 为更新时间戳（epoch 毫秒） |
| `agent_run` | `JdbcAgentRunStore` | 长任务 run 状态（`QUEUED/RUNNING/COMPLETED/FAILED/CANCELLED`）、租约 `lease_owner/lease_until`、`attempt` fencing、`cancel_requested`、幂等键与用量摘要；`(user_id, idempotency_key)` 与 `(session_id, active_key)` 唯一约束兜底幂等与单会话单活跃 |
| `conversation_message` | `JdbcConversationMessageStore` | 会话输入/助手消息，`content_encrypted` 仅存 `ENC1:` 密文；按 `(session_id, created_at)` 索引支持游标分页，供保留清理与历史消息接口使用 |
| `agentscope_admin_config` | `JdbcAdminConfigStore` | 管理后台运行时覆盖项（系统提示词、压缩开关与阈值、禁用工具 / 技能），键值均为字符串；每次创建 Agent 时读取 |
| `agentscope_custom_tool` | `JdbcCustomRegistryStore` | 管理页新增的自定义 HTTP 工具：描述、入参 JSON Schema、请求方法、URL 模板、静态请求头、超时、启用位 |
| `agentscope_custom_skill` | `JdbcCustomRegistryStore` | 管理页新增的自定义技能：描述 + Markdown 正文 + 启用位；与内置技能同名时运行期覆盖内置 |
| `agentscope_attachment` | `JdbcAttachmentStore` | 聊天附件元数据：原始文件名、MIME、大小、存储策略与定位键；字节由 `AttachmentStorage` 策略（当前为本地固定目录）负责 |

`agentscope_sessions` 的表结构必须与所用版本的 `agentscope-extensions-jdbc` 方言保持一致（SQL 文件头部有说明），升级扩展版本时需同步核对。SQLite 默认文件位于 `.agentscope/agentscope.db`，备份与恢复方式见「0.1 数据库初始化与备份」。

### 配置

数据源配置在 `application.yml`：

```yaml
spring:
  datasource:
    url: jdbc:sqlite:.agentscope/agentscope.db
    driver-class-name: org.sqlite.JDBC
```

- 启动时自动创建 SQLite 数据库文件所在目录（仅目录，不建表）。
- SQLite 连接池固定为单连接（`maximumPoolSize=1`），避免多连接并发写触发 `SQLITE_BUSY`。

### SQL 管理约定

- **DDL**：只存在于 `resources/db/schema-*.sql`，Java 代码不出现 `CREATE / ALTER / DROP` 等建表语句。
- **DML**：集中定义在 `PermissionSql` / `ModelConfigSql` / `AgentRunSql` / `MessageSql` 常量中（完整 SQL，不使用方法内字符串拼接），统一使用 `?` 占位符并由 `PreparedStatement` 绑定参数。
- **官方存储**：`agentscope_sessions` 的 DML 由 `agentscope-extensions-jdbc` 的方言实现管理（内部同样全部使用预编译参数），本项目不重复实现。
- **跨库写入**：权限表与模型配置表写入采用“事务内先 `UPDATE`，未命中再 `INSERT`”的通用写法，不依赖各数据库私有的 upsert 语法。

### AgentState 落库配置与裁剪

Harness 已在运行期做上下文压缩（`triggerMessages=30`、`keepMessages=10`）；持久化层再增加一道兜底，
避免压缩关闭、压缩失败或上下文异常增长时状态 JSON 无限膨胀：

```yaml
agentscope:
  state:
    context-keep-messages: 40   # 落库保留的上下文消息条数（含 compaction 摘要）；0 表示关闭裁剪
```

- **何时裁剪**：仅当 `context` 超过 `context-keep-messages` 时生效，`save` 与 `saveIfVersion` 都会裁剪，读操作不裁剪；上限内的状态原样落库，设置 `0` 关闭裁剪。
- **裁剪规则**（`TrimmingAgentStateStore`）：只做消息选择，不修改消息内容——保留最近一条 compaction 摘要消息 + 最近 N 条消息；预算内尽量保留最近一条 user 消息；裁剪后的后缀不从 TOOL 消息开始，避免留下孤立工具结果。thinking 块与摘要消息正文均原样保留。
- **保留的字段**：permissionContext、toolContext、tasksContext、planModeContext、summary、replyId、curIter、shutdownInterrupted 等全部原样保留。本项目启用了计划模式、任务列表和子 Agent，裁剪只替换 context，不能清空这些字段，否则会破坏运行期状态恢复。
- **版本能力**：`TrimmingAgentStateStore` 完整委托 `supportsVersioning` / `getVersioned` / `saveIfVersion`，不因包装丢失 CAS 乐观并发。

### 读写流程

1. **新会话**：`getVersioned` 查不到 `agent_state` 时，先查权限表；仍不存在则用演示层提供的 `PermissionContextState` Bean（由 `DemoPermissionConfiguration` / `DemoPermissionPolicy` 按 `demo.agent.permission-mode` 构建）作为默认权限，返回 version=0 的初始 AgentState。
2. **权限变更落库**：`/perm` 切换模式、HITL 确认追加 ALLOW 规则后，框架保存 `agent_state`，`PermissionAwareAgentStateStore` 在保存成功（含 CAS 成功）后把 `permissionContext` 同步写入权限表；`saveIfVersion` 冲突失败时不同步。
3. **已有会话**：加载 `agent_state` 后以权限表为准回填权限上下文，避免重启后权限被静态默认模板覆盖；只有 `agent_state` 而无权限表记录的历史数据会补写权限表，权限上下文为空的历史数据会用默认模板补齐。
4. **删除会话**：`delete(userId, sessionId)` 同时删除 `agent_state` 与权限表记录。
5. **不设置 `builder.permissionContext`**：AgentScope 2.0.5 的 `ReActAgent` 首次加载会话时若 builder 提供了初始权限会覆盖数据库中的权限；初始权限改由装饰器仅对新会话注入，保证 `BYPASS` 等运行期变更跨重启生效。

### 切换其他数据库

1. 把 `spring.datasource.*` 换成目标数据库的 URL / 驱动 / 用户名 / 密码，并在 `starter/pom.xml` 引入对应 JDBC 驱动依赖；
2. 使用对应的初始化脚本执行建表：当前仓库提供 `db/schema-mysql.sql`；若使用 PostgreSQL / H2 等其他数据库，可参考该脚本按目标方言调整列类型后执行（`agentscope_sessions` 表结构需与官方扩展方言一致）。

- AgentState：官方 `AbstractJdbcDialect` 通过 SPI 自动识别 SQLite / MySQL / PostgreSQL / H2，使用对应方言读写 `agentscope_sessions`。
- 权限表：`JdbcPermissionStateStore` 的 SQL 为跨库通用语法，列类型在各 `schema-*.sql` 中按数据库选择（MySQL `LONGTEXT`、H2 `CLOB`、SQLite/PostgreSQL `TEXT`）。
- 模型配置表：`JdbcModelConfigStore` 同样为跨库通用 SQL；`stream` / `enabled` 在 SQLite/MySQL 中使用 `INTEGER` / `TINYINT` 布尔语义，其他数据库可按方言调整为 `BOOLEAN`。

### 测试

```bash
mvn -pl starter test
```

测试库会先执行 `db/schema-sqlite.sql` 初始化，模拟部署方建表步骤（应用不自动建表）：

- `SqlitePersistenceTest`：官方方言自动识别、AgentState CRUD + CAS 版本、权限表 CRUD、重启恢复与默认权限隔离。
- `TrimmingAgentStateStoreTest`：超限裁剪、上限内原样落库、摘要保留、最近 user 保留、TOOL 后缀清理、关闭裁剪、版本委托与 CAS 透传。
- `HarnessAgentPersistenceIntegrationTest`：真实 `HarnessAgent` 切换权限模式、修改 AgentState 后重建 Agent 从 SQLite 恢复。
- `PersistenceConfigurationTest`：Spring 装配（SQLite 数据源、初始化脚本建表、Store Bean 读写与 CAS、`agentscope.state.*` 配置驱动裁剪、缺表快速失败提示）。
- `SensitiveTextCipherTest`：通用 AES-GCM 加解密往返、随机 IV、错误密钥 / 密文篡改、未配置密钥、拒绝明文与非法参数。
- `JdbcModelConfigStoreTest`：模型配置表 CRUD、nullable 字段、缺表快速失败提示。
- `ModelConfigServiceTest`：数据库优先与字段继承、停用 / 无记录回退 `demo.model.*`、离线模式、热刷新成功与失败保留旧模型、保存加密 / 保留 / 清除 Key、非法配置拒绝。
- `ModelConfigurationTest`：Spring 装配启动加载数据库配置、离线启动、缺表快速失败。
- `ModelProviderTest`：策略选择、自定义策略注册、厂商特有校验、相同配置节点内缓存复用与不同 Provider 实例隔离。
- `ModelConfigControllerTest`：HTTP 接口查询 / 更新 / 刷新 / 删除、脱敏响应、非法参数 400、离线状态响应。
- 扩展能力测试：`McpToolsConfigFactoryTest`、`RagComponentsTest`、`LongTermMemoryTest`、`SkillComponentsTest`、`ChannelGatewayLifecycleTest`、`ToolAdvancedTest`、`AgentFactoryToolGroupTest`、`StructuredOutputServiceTest`、`ChatStructuredControllerTest`、`RunInputMetadataCodecExtendedTest`、`ChatRunServiceExtendedTest`、`PermissionLevelSixModesTest`、`RateLimiterTest`、`SandboxFilesystemSpecFactoryTest`、`ModelFallbackAndBroadcastTest`、`OssAttachmentStorageTest`。
- 异步 run / SSE 测试（默认全部使用内存队列与内存事件日志，不依赖外部 Kafka 或网络）：
  - `RunStateMachineTest`、`JdbcAgentRunStoreTest`、`JdbcConversationMessageStoreTest`：run 状态机、CAS/租约/幂等唯一约束、消息加解密与游标分页；
  - `ChatRunServiceTest`：创建/幂等重放/幂等冲突/单会话活跃 409/活跃上限 429/频率限流 429、入队失败收敛、取消幂等、历史分页与归属校验；
  - `RunWorkerTest`、`RunWorkerCancelTest`、`RunLeaseManagerTest`、`RunReaperTest`：事件映射、终态顺序、超时、取消、部分输出保存、租约续租/fencing、Reaper 回收过期租约与重发滞留命令；
  - `RunEventPublisherTest`：增量聚合窗口/字符阈值、事件顺序、终态结束、写入失败重试与跳过；
  - `RunSseServiceTest`：按 offset 重放 + tail、`Last-Event-ID` 优先级、游标 400/410、心跳无 id、断开不取消 run、终态合成与数据库兜底、流中异常转 `run_failed`；
  - `ChatRunControllerTest`：WebTestClient 覆盖创建 202/200、查询、取消 202/200、历史分页、鉴权 401/归属 404、SSE 响应头与流前 JSON 错误；
  - `WorkerLifecycleTest`：启动/停止幂等、宽限期等待、宽限期超时释放租约回 `QUEUED` 不写终态、Reaper/队列启停；
  - `SessionRetentionServiceTest`、`RunPropertiesTest`：保留清理分批删除与活跃 run 保留、配置默认值/kebab-case 绑定/非法值校验。

Kafka 真实集群集成测试（`RunSseKafkaIT`）默认跳过；启动本地 Compose Kafka 后可显式启用：

```bash
docker compose up -d --wait
KAFKA_IT_ENABLED=true KAFKA_BOOTSTRAP_SERVERS=localhost:9092 \
  mvn -pl starter test -Dtest=RunSseKafkaIT
```

## 说明

- 当数据库 `agentscope_model_config` 无启用配置且 Spring 属性 `demo.model.api-key` 为空（默认占位读取 `DASHSCOPE_API_KEY`）时，
  `ModelConfigService` 标记模型未激活，`ReloadableModel` 仍作为 `Model` Bean 注入 `HarnessAgent`；应用仍会启动、初始化工作区并打印离线组件地图，方便阅读代码结构。
  此时真正调用模型会抛出带配置指引的异常；补全配置并调用 `ModelConfigService#refresh()` 后即可原子切换为可用模型。
- 工作区、状态与记忆默认生成在启动目录下的 `.agentscope/`（已加入 `.gitignore`）。
- 演示工作区模板（`resources/workspace-template/`）与示例工作区初始化（`DemoWorkspaceInitializer`）属于演示内容；生产环境应提前准备工作区文件，或删除 `org.example.demo` 包。
- API 使用严格对齐 AgentScope Java 2.0.5（官方文档：<https://java.agentscope.io/v2.0.5/zh/docs/quickstart>）。
