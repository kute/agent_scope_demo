# caigou-agent 通用脚手架能力对比评估与 L3 生产架构方案

> 评估对象：`/Users/kute/work/ideawork/caigou-agent`（只读分析，未修改其代码）
> 目标基线：`/Users/kute/work/ideawork/agent_scope_demo`（当前 `main`，提交 `4c6151f`，43 个测试通过）
> 目标形态：**企业级生产脚手架，支持 WebFlux + HTTP SSE + 长任务（L3），采用 Kafka 作为持久化任务队列与事件日志；Kafka 由 Docker Compose 编排，数据库使用 SQLite**
> 结论性质：本报告只给出评估、架构与改造计划，**本次不修改任何脚手架代码**。

---

## 1. 结论摘要

`caigou-agent` 中真正值得沉淀的是 **AgentScope 运行时装配契约、流式事件协议、可观测性、韧性治理、上下文治理**。但它的聊天与流式实现仍属于 **L2（可恢复流）**：有 `turnId`、SSE 帧缓存、`Last-Event-ID` 重放和取消，但没有持久化 run 状态机、Worker 队列、租约与崩溃恢复，也没有把“生成”和“HTTP 连接”彻底解耦。

既然目标明确为企业级生产脚手架，并且要支持长任务，建议直接按 **L3-lite（持久化执行）** 设计：

> **API/Worker 逻辑分离 + 持久化 Run 状态 + Kafka 任务队列与每 run 事件日志 + AgentState checkpoint + WebFlux SSE + 最终消息落库；外部依赖只新增 Kafka，由 Docker Compose 先启动并通过健康检查后再启动服务；数据库沿用 SQLite，不引入 MySQL 服务。**

这里的 L3-lite 是：

- 有 run 状态机、队列、租约、重试、恢复；
- 有可重放事件日志和游标过期语义；
- 有 checkpoint 和优雅下线；
- 但**不引入 Temporal、微服务拆分、完整事件溯源**，避免过度设计。

### 最终选型

| 能力 | 结论 | 说明 |
| --- | --- | --- |
| WebFlux | **采用** | 原生适配 AgentScope `Flux`，SSE、取消传播、长连接更自然；JDBC 阻塞调用隔离到 `boundedElastic` |
| HTTP SSE 聊天 | **采用** | `POST` 创建 run + `GET` 订阅 SSE；支持 `Last-Event-ID` 重放、心跳、独立取消 |
| L3 长任务执行 | **采用（L3-lite）** | Run 表 + Kafka 命令队列/事件日志 + Worker + 租约/重试 + AgentState checkpoint |
| Kafka | **采用** | 作为持久化任务命令队列与事件日志；副本/ISR、`acks=all`、幂等生产者、按时间/大小保留；比 Redis Streams 更适合持久化与多实例可靠消费 |
| Redis | **不再引入** | 主链路不需要：活跃 run、租约、取消、幂等由数据库承担；队列与事件日志由 Kafka 承担，减少一个中间件与双写一致性问题 |
| 外部依赖启动 | **Docker Compose（仅 Kafka）** | 新增 `docker-compose.yml` 只编排 Kafka（KRaft）；数据库使用 SQLite，随应用本地文件运行，无需容器；服务启动前先启动 Kafka 并等待健康检查通过 |
| Extension 扩展契约 | **采用** | 保持 AgentScope 为唯一执行内核，不造第二套执行引擎 |
| 可观测性 | **采用** | TraceId + 模型 TTFT/耗时 + runId/queue/worker/Kafka lag 指标；OTLP 通用化，不绑定 Langfuse |
| 韧性治理 | **采用（参数化）** | 模型/工具超时、重试、待处理工具恢复、轮次预算 |
| 上下文压缩 | **部分采纳** | 保留 SDK compaction；吸收摘要清洗和观察中间件，去掉采购专用提示词 |
| 会话消息流水 | **采用** | `conversation_message` 只做历史回放，不作为 Agent 上下文回源；复用现有加密 |
| 鉴权 | **采用（最小实现）** | API Key/JWT 可插拔；保护 run/stream/config 接口；不搬 CAS/Aroute |
| 模型路由/降级 | **暂不采用** | 当前单模型热切换已够；不引入多智能体平台路由 |
| 附件/沙箱/技能平台 | **后续可选** | 与长任务主链路解耦，按真实需求再做 |
| 多智能体管理台/渠道/采购工具 | **不采纳** | 业务/公司平台专用 |

> 安全前提：`caigou-agent` 的 `application.yml` 含有内部地址和凭据类配置。本报告不复制任何密钥、密码、Token、连接串或内部地址。迁移后的敏感配置继续通过环境变量或本地忽略文件注入。

---

## 2. 当前脚手架基线

当前 `agent_scope_demo` 已具备：

- Spring Boot 3.1.12 + JDK 17 + AgentScope Java 2.0.5，单模块 `starter`。
- Spring MVC（`spring-boot-starter-web`），仅暴露模型配置接口 `/api/model/config`。
- `agentscope-extensions-jdbc` 方言 SPI，默认 SQLite，另提供 MySQL 脚本；启动只校验表、不自动建表。
- `AgentStateStore` 装饰链：`JdbcAgentStateStore -> TrimmingAgentStateStore -> PermissionAwareAgentStateStore`，且当前裁剪实现保留了 `supportsVersioning/getVersioned/saveIfVersion` 乐观锁能力。
- 权限状态持久化：`PermissionStateStore/JdbcPermissionStateStore/PermissionSql`。
- 模型配置：数据库 `agentscope_model_config` 优先 + `demo.model.*` 兜底；`SensitiveTextCipher` 使用 AES-256-GCM `ENC1:` 密文；`ModelConfigService` 支持校验、字段继承、原子热刷新；`ModelConfigController` 提供查询/更新/删除/刷新。
- 工作区：`WorkspaceInitializer` 钩子 + 演示层 `DemoWorkspaceInitializer`；classpath 技能仓库与子 Agent 示例。
- 装配集中：`scaffold.config.AgentConfiguration` 直接构建单个 `HarnessAgent`，工具、中间件、Builder 配置都写在一个方法中。
- 测试：43 个通过，覆盖模型配置、加解密、持久化装饰器、SQLite 集成测试等。

面向 L3 的主要缺口：

1. 没有稳定扩展契约，新增业务 Tool/中间件/Builder 配置需要改 `AgentConfiguration`。
2. 没有 HTTP 聊天/SSE，也没有 run 概念。
3. 没有任务队列、Worker、租约、重试、崩溃恢复。
4. 没有事件日志和断线重放。
5. 没有会话消息流水和保留策略。
6. 没有鉴权、TraceId、模型耗时、队列/Worker 指标。
7. 模型/工具调用缺少超时、重试和轮次预算治理。
8. 模型配置接口默认未鉴权。

---

## 3. 目标生产架构（L3-lite）

### 3.1 总体结构

```text
┌────────────────────────────────────────────────────────────────────┐
│ Browser / 调用方                                                    │
│  1. POST /api/chat/runs            创建 run                         │
│  2. GET  /api/chat/runs/{id}/stream 订阅 SSE（Last-Event-ID）       │
│  3. POST /api/chat/runs/{id}/cancel 显式取消                        │
└───────────────┬────────────────────────────────────────────────────┘
                │
                ▼
┌────────────────────────────────────────────────────────────────────┐
│ API Plane（WebFlux / Netty，可水平扩容）                            │
│ - 鉴权、租户归属、限流、参数校验                                    │
│ - 创建/查询/取消 run                                                │
│ - SSE：Kafka 事件日志按 offset 重放 + tail + 心跳 + 游标校验        │
│ - 历史消息查询                                                      │
└───────────────┬───────────────────────────────┬────────────────────┘
                │ 写 run 状态/消息               │ 按 partition/offset 读取事件
                │ 生产 run 命令                   │
                ▼                               ▼
┌──────────────────────────┐        ┌──────────────────────────────────┐
│ DB（SQLite；可换 MySQL）  │        │ Kafka（持久化消息日志）           │
│ - agent_run 状态机/租约   │        │ - agent.runs.commands 任务命令    │
│ - conversation_message    │        │   key=sessionId，消费组 agent-workers│
│ - agentscope_sessions     │        │ - agent.runs.events 每 run 事件日志│
│ - 关键审计事件（可选）     │        │   key=runId，按时间/大小保留       │
└───────────────▲──────────┘        │ - agent.runs.commands.dlt（可选） │
                │ checkpoint/最终消息   └──────────┬───────────────────┘
                │                    produce 事件/命令 │
                │                                     ▼
┌───────────────┴────────────────────────────────────────────────────┐
│ Worker Plane（同一制品的 worker profile，可独立扩容）             │
│ - 消费 agent.runs.commands（手动提交 offset）                      │
│ - 数据库 CAS 更新 RUNNING、写租约、续租、fencing                   │
│ - 调用 AgentRuntime / AgentScope                                  │
│ - 事件聚合后 produce 到 agent.runs.events                          │
│ - 终态落库、保存消息、提交 offset；优雅下线                        │
└───────────────────────────────────────────────────────────────────┘
```

### 3.2 为什么这样分层

- **API 与 Worker 逻辑分离，但先不拆微服务**：同一个 Spring Boot 制品，通过 `app.role=api|worker|all` 或 Spring profile 启动不同角色。API 和 Worker 可独立扩容，但共享领域模型、配置和构建产物，避免早期微服务化带来的部署与治理成本。
- **数据库是事实源，Kafka 是持久化传输与事件日志**：run 状态、租约、最终消息、AgentState 在数据库；Kafka 承载任务命令与每 run 事件流，提供持久化、多副本、消费进度管理和按 offset 重放。**部分数据库提交与 Kafka produce 不是原子操作**，因此：
  - 创建 run 后若 produce 失败，run 标记 `FAILED / ENQUEUE_FAILED` 并返回 `503`；
  - Reaper 周期性扫描数据库中滞留的 `QUEUED` run 与租约过期的 `RUNNING` run，**重新 produce 命令**，以数据库状态对 Kafka 进行对账，覆盖“DB 已提交但 produce 前崩溃”的窗口；
  - 消费端以数据库 CAS 为准，重复命令被忽略并提交 offset，保证端到端幂等。
- **HTTP 连接不是执行者**：`POST` 只创建 run 并发送命令，立即返回 `202 + runId`；`GET` SSE 只是订阅者，从 Kafka 按 partition/offset 读取事件。客户端断开只结束订阅，不默认终止生成；真正停止走独立 cancel 接口，由 Worker 轮询数据库取消标记并中断本地执行。
- **AgentScope 仍是唯一执行内核**：Worker 通过 `AgentRuntime` 门面调用 `HarnessAgent`，不复制 SDK 执行逻辑，也不引入第二套 Agent 框架。

### 3.3 L3-lite 的能力边界

必须具备：

- Run 状态机：`QUEUED -> RUNNING -> COMPLETED/FAILED/CANCELLED`，可选 `WAITING_APPROVAL`。
- Kafka 命令消费、数据库租约、重试、拒绝/死信记录。
- 每 run 事件日志，支持 `Last-Event-ID` 重放。
- Worker 崩溃后从数据库 run 状态 + AgentState checkpoint 恢复。
- 优雅下线：停止领取新任务，完成或 checkpoint 当前任务后退出。
- 工具副作用幂等键（至少对写操作强制）。

明确不做：

- 不做 Temporal 级通用工作流引擎；
- 不做逐 token 数据库落库；
- 不做完整事件溯源（Event Sourcing）；
- 不把 API/Worker 拆成多个仓库或微服务；
- 不做多智能体平台、模型档位路由、渠道机器人。

### 3.4 外部依赖与 Docker Compose 启动编排

外部依赖只新增 **Kafka**，数据库沿用 **SQLite**（本地文件，随应用启动），因此 Compose 只负责 Kafka，**先启动 Kafka 并等待健康检查通过，再启动服务**：

- 新增根目录 `docker-compose.yml`，只包含一个 `kafka` 服务：
  - Apache Kafka（KRaft 单节点，无 ZooKeeper），映射 `9092`，命名卷持久化；
  - 健康检查通过 `kafka-broker-api-versions.sh` 或 `kafka-topics.sh` 探测，`healthcheck` 保证 Compose 能判断就绪；
  - 本地单 broker 只用于开发，副本数固定为 1，不作为生产配置。
- 新增 `scripts/dev-up.sh`：`docker compose up -d --wait`（Compose v2 等待健康检查）→ 确认 Kafka 就绪 → 再执行 `mvn -q -pl starter spring-boot:run -Dspring-boot.run.profiles=docker`。
- 新增根目录 `.env.example` 占位示例（端口、Topic 名等非敏感默认值）；`.env` 加入 `.gitignore`，未来 Kafka SASL/ACL 凭据只从环境变量注入。
- 新增 `starter/src/main/resources/application-docker.yml` 示例：只覆盖 `spring.kafka.bootstrap-servers` 与 `demo.run.role=all`；**不切换数据源**，仍使用 SQLite；只使用 `${ENV:默认}` 占位，不写真实凭据。
- Kafka topic 由应用启动时的 `KafkaAdmin`/`NewTopic` 幂等创建（分区数、副本数可配，本地单 broker 副本数 1）；生产环境要求 Kafka 集群 ≥ 3 broker、副本数 ≥ 3、`min.insync.replicas=2`、`acks=all`，并关闭 broker 自动建 topic。
- 数据库仍保持“应用只校验表、不自动建表”：SQLite 数据库文件由本地初始化脚本创建，不依赖 Compose；`schema-mysql.sql` 仅作为未来切换 MySQL 的兼容脚本保留，本地不启动 MySQL。
- 这样本地只需 Docker 跑一个 Kafka，SQLite 零额外运维，符合“单机可跑、生产可扩”的目标。

---

## 4. 模块评估总表（按 L3 目标重新评估）

| 模块 | caigou-agent 实现 | 评估 | L3 目标方案 |
| --- | --- | --- | --- |
| 扩展契约 | `agent/contract/*`、`AgentFactory`、`DefaultAgentRuntime`、`AgentEventMapper` | **采纳核心** | 保留三 Extension + Runtime 门面 + 事件映射；去掉业务 Profile/Namespace |
| 模型接入 | `ModelProvider`、`ModelRoutingService` | 部分 | 保留现有 `ModelProvider/ReloadableModel`；不迁路由平台 |
| 聊天/SSE | `ChatController/ChatService/SseProtocolAdapter/SseFrameCache` | **重设计后采纳** | WebFlux + Run API + Kafka 事件日志（按 partition/offset 重放）+ Last-Event-ID；不照搬 Redis List 内存缓存 |
| 长任务执行 | caigou 只有进程内 active turn，无队列/租约/恢复 | **新增（L3）** | Run 表 + Kafka 任务命令队列 + Worker + DB 租约/重试 + Reaper 对账 + checkpoint |
| 会话存储 | `SessionStateStore/MysqlSessionStateStore/SessionRetentionService` | **部分采纳** | JDBC 实现 + 加密 + 保留清理；不引入 MyBatis-Plus/业务会话表 |
| 状态裁剪 | `TrimmingAgentStateStore/PathSafeAgentStateStore` | 部分 | 保留当前更强的裁剪；补摘要清洗；PathSafe 低优先级 |
| 鉴权 | `AuthWebFilter/IdentityProvider/Header/JWT/CAS` | **部分采纳** | 最小 IdentityProvider + API Key/JWT；不迁 CAS/Aroute/平台角色 |
| 可观测性 | `TraceIds/TraceWebFilter/ModelLatencyMiddleware/TracingConfiguration` | **采纳核心** | TraceId + 模型 TTFT/耗时 + run/queue/worker 指标；OTLP 通用化 |
| 上下文压缩 | `CompactionAgentBuilderContributor/观察中间件/摘要清洗` | **部分采纳** | SDK compaction + 配置化阈值 + 通用摘要提示；去采购文案 |
| 韧性 | `RuntimeResilienceAgentBuilderContributor/IterationBudgetMiddleware` | **采纳（参数化）** | 模型/工具超时、重试、待处理工具恢复、轮次预算；文案通用化 |
| 子 Agent | `SubagentAgentBuilderContributor` | 部分 | 增加关闭开关；示例保留在 demo |
| 工具 Schema | `AvailableToolSchemaMiddleware` | 可选 | 有真实问题再引入 |
| Workspace/Skill | `WorkspaceSkillBootstrapper/平台 Skill` | 不直接采纳 | 保留当前 `WorkspaceInitializer` + `ClasspathSkillRepository` |
| 附件 | `AttachmentService/S3/文档解析` | 后续可选 | 先做 SPI + 本地存储；不引入 S3/POI 到核心 |
| 沙箱 | `SandboxController/LocalSandboxService/AgentLoop` | 不采纳核心 | 保留 SDK 本地/Docker filesystem；AgentLoop 专用 |
| 业务平台/渠道 | `biz/**`、CAS、Aroute、飞书/企微、采购工具 | **不采纳** | 明确隔离，不进入通用脚手架 |

---

## 5. 逐模块设计与落地

### 5.1 扩展契约与 Runtime 门面

**采纳 caigou 的骨架，去掉业务语义。**

新增：

- `org.example.scaffold.runtime.contract`
  - `ToolExtension`
  - `MiddlewareExtension`
  - `AgentBuilderExtension`
  - `AgentRuntime`
  - `AgentCommand`（`runId/sessionId/userId/input/traceId`）
  - `AgentRuntimeEvent`（`Start/Thinking/Content/ToolStart/ToolEnd/End/Error`）
- `org.example.scaffold.runtime`
  - `AgentFactory`：收集 Extension 创建 `HarnessAgent`
  - `DefaultAgentRuntime`：每轮执行、并发互斥、取消、资源关闭
  - `AgentEventMapper`：SDK 事件 -> 稳定 `AgentRuntimeEvent`
  - `RuntimeConfiguration`

改造：

- `scaffold.config.AgentConfiguration` 只保留模型、状态存储、工作区等基础装配；示例工具/中间件改为 Extension Bean。
- `AgentDemoRunner` 改为依赖 `AgentRuntime`。
- 新增 `RuntimeBoundaryTest`：`runtime.contract` 不得依赖 `runtime` 实现；`demo` 只能依赖 contract。

**不迁**：`AgentProfileResolver`、`AgentProfile`、`NamespaceKey`、`ModelRoutingService`、`AgentExecution` 平台上下文。

---

### 5.2 WebFlux + Run API + SSE（核心改造）

**为什么采用 WebFlux**

- AgentScope 输出是 Reactor `Flux`，WebFlux 可直接映射为 `Flux<ServerSentEvent<RunEvent>>`。
- 取消、背压、长连接管理比 MVC `SseEmitter` 更自然。
- 既然目标明确要生产级 SSE，直接采用 WebFlux，避免未来从 MVC 二次迁移。

**注意**：

- 替换 `spring-boot-starter-web` 为 `spring-boot-starter-webflux`，避免两者同时存在导致 Boot 仍选择 MVC。
- JDBC、文件 IO、部分 Agent 阻塞调用必须 `subscribeOn(Schedulers.boundedElastic())`，不能阻塞 Netty 事件循环。
- `ModelConfigController` 保持普通 JSON 接口，但测试从 MockMvc 迁移到 WebTestClient。

**API 设计**

```text
POST   /api/chat/runs
       请求：sessionId, input, idempotencyKey
       响应：202 { runId, sessionId, status, streamUrl, createdAt }

GET    /api/chat/runs/{runId}
       响应：run 状态、错误码、usage、最终消息引用

GET    /api/chat/runs/{runId}/stream
       Header/Query: Last-Event-ID
       响应：text/event-stream

POST   /api/chat/runs/{runId}/cancel
       响应：202/200

GET    /api/chat/sessions/{sessionId}/messages?before=&limit=
       响应：历史消息游标分页
```

**SSE 事件协议**

```text
run_started     runId、sessionId、模型信息
content         增量文本
thinking        思考增量（可选）
tool_start      工具名、调用 ID
tool_end        工具名、状态、耗时
heartbeat       心跳（不进入业务缓存）
run_completed   最终状态、usage
run_failed      安全错误码 + 用户可读文案
run_cancelled   取消确认
```

要求：

- 事件使用稳定 DTO，不直接暴露 SDK 事件类。
- 事件 `id` 使用 Kafka 事件记录坐标 `<partition>:<offset>`（runId 固定映射到同一分区，天然按 run 单调有序），支持按 offset `seek` 重放；不额外维护 `seq` 双标识。
- 支持 `Last-Event-ID` 重放；游标早于 Kafka 分区起始 offset（已被保留策略清理）返回 `410 Gone`，前端改查 run 最终状态/历史消息，**不能静默漏事件**。
- 心跳 15 秒左右；心跳不写入 Kafka 和会话记录。
- 客户端断开只结束订阅，不自动取消 run；取消必须走独立接口。
- 反向代理关闭 buffering，设置 `X-Accel-Buffering: no`，排除 gzip，调整 idle timeout。

**与 caigou 的差异**

caigou 的 `ChatService` 把 active turn 放在进程内 `ConcurrentHashMap`，`SseFrameCache` 用 Redis List 保存帧；这在单实例/中小规模可用，但：

- 没有 run 状态机；
- 没有 Worker 队列；
- 没有租约/重试/恢复；
- 内存缓存无界，只有访问时清理；
- Redis List 不适合多消费者和可靠消费，持久化保障也弱于 Kafka。

因此**只吸收其协议和“订阅与生成解耦”的思想，不照搬实现，也不引入 Redis**。

---

### 5.3 L3 长任务执行：Run、Kafka、Worker、恢复

#### 5.3.1 Run 状态机

```text
QUEUED
  -> RUNNING
      -> COMPLETED
      -> FAILED
      -> CANCELLED
      -> WAITING_APPROVAL（可选，HITL）
            -> RUNNING
```

`agent_run` 表建议字段：

```text
run_id PK
session_id
user_id
status
active_key                  -- 活跃态为 ACTIVE，终态置 NULL；与 session_id 组成唯一约束，DB 层保证单会话单活跃 run
input_message_id            -- 关联 conversation_message，避免明文重复存储
output_message_id
error_code
error_message
attempt                     -- 每次领取执行 +1，同时作为 fencing token
max_attempts
lease_owner
lease_until
cancel_requested            -- 取消标记（0/1），Worker 执行期间轮询
idempotency_key             -- 用户维度唯一，防重复提交
trace_id
usage_json
created_at
started_at
finished_at
updated_at
```

用户输入和助手输出存 `conversation_message`（加密），run 表只存编排元数据和引用，避免重复存敏感正文。单会话单活跃 run 由数据库唯一约束 `(session_id, active_key)` 保证（`active_key` 仅活跃态为 `'ACTIVE'`，终态为 `NULL`；MySQL/SQLite 唯一索引均允许多个 `NULL`），不依赖外部组件。

#### 5.3.2 Kafka 主题与事件日志

```text
agent.runs.commands         任务命令队列
  key = sessionId           同一会话命令有序；payload 含 runId/sessionId/traceId
  retention = 7d            命令保留，便于重放/排障
  consumer group = agent-workers，enable.auto.commit=false，手动提交 offset

agent.runs.events           每 run 事件日志
  key = runId               runId 固定落到同一分区，partition 内 offset 单调递增
  cleanup.policy = delete   按时间（默认 2h，可配）与大小保留；不按 run 过期，过期语义由 API 判断
  event id = {partition}:{offset}，SSE 直接作为 Last-Event-ID

agent.runs.commands.dlt     可选死信主题：反序列化失败/非法命令，保留 14d，供告警与人工排查
```

关键点：

- **生产端可靠性**：`acks=all`、`enable.idempotence=true`、重试次数有上限、`compression.type=lz4|zstd`；producer 发送同步等待 metadata（带超时），失败按失败语义处理，不静默吞掉。
- **消费端语义**：Worker 侧手动提交 offset；业务处理成功（终态落库 + 终态事件已 produce）后再提交，属至少一次投递；数据库 CAS 保证重复命令幂等。
- **事件聚合**：`content`/`thinking` 增量按时间窗口（默认 50–100ms）或字符阈值合并后 produce，避免逐 token 写 Kafka；`tool_start/tool_end/run_completed` 等状态事件立即 produce。
- **事件保留**：Kafka 保留时间到期后，旧游标再请求 SSE 返回 `410`；最终状态与最终消息在数据库，不受事件过期影响。
- **SSE 读取**：每条 SSE 连接按 runId 计算分区并 `assign(partition)`，从 `Last-Event-ID` 对应 offset 之后 `seek` 并持续 poll/tail；通过分区 `beginningOffsets` 校验游标是否过期（早于起始 offset 返回 `410`）；只保留该 runId 的事件。优先使用 `reactor-kafka` 的 `KafkaReceiver`（手动 assign/seek），不可行时用有界 poll 循环包装到 `boundedElastic`，并在取消订阅时及时关闭 consumer。
- **终态兜底**：SSE 空闲检查时（默认 5s）核对数据库 run 状态；若数据库已终态但 Kafka 事件日志缺少终态事件（覆盖“DB 提交成功但 produce 终态事件失败/崩溃”的窗口），补发一条合成终态事件后结束流。
- **Topic 创建**：应用使用 `KafkaAdmin`/`NewTopic` 幂等创建（分区数、副本数从配置读取；本地 Compose 单 broker 副本数 1，生产 ≥ 3）；生产 broker 关闭自动建 topic。
- **不再引入 Redis**：命令队列、事件日志、取消、租约、活跃 run 均由 Kafka + 数据库承担；减少一个外部中间件和“DB/Redis 双写一致性”问题。

#### 5.3.3 Worker 执行

```text
消费 agent.runs.commands（key=sessionId）
  -> 解析 payload(runId)
  -> DB CAS：QUEUED -> RUNNING，attempt+1，写 lease_owner/lease_until
     （若已终态/已被其他 Worker 领取/attempt 超限 -> 忽略并提交 offset）
  -> 读取输入消息并解密
  -> AgentRuntime.stream(command)
  -> 每个事件映射 RunEvent -> 聚合 produce 到 agent.runs.events
  -> 终态：CAS 更新 run 状态（校验 lease_owner + attempt）、保存助手消息与部分输出、produce 终态事件
  -> 提交该命令 offset
```

- **取消**：`POST /cancel` 对 `QUEUED` 直接 CAS 到 `CANCELLED`；对 `RUNNING` 写 `cancel_requested=1`，Worker 执行期间每 ≤ 1s 检查 DB 标记，调用 `AgentRuntime.cancel(runId)` 并落 `CANCELLED`。取消接口幂等。
- **超时**：Worker 侧 run 级超时触发本地取消，CAS 落 `FAILED / RUN_TIMEOUT`。
- **恢复策略**：
  - Worker 崩溃或失联后，**Reaper 不依赖 Kafka 分区 rebalance，而按数据库状态对账**：扫描 `RUNNING` 且 `lease_until` 过期的 run；
  - `attempt < max_attempts`：CAS 释放租约并把 run 置回 `QUEUED`（或保留原态由新 Worker CAS 领取），重新 produce 命令；`attempt` 作为 fencing token，旧 Worker 的迟到写回因 CAS 失败而被拒绝；
  - 超过最大尝试次数：CAS 落 `FAILED / LEASE_EXPIRED_MAX_ATTEMPTS`；
  - 扫描滞留 `QUEUED` 超过阈值（如 30s）的 run 并重新 produce 命令，覆盖“DB 事务提交后、produce 前崩溃”的双写窗口；
  - Kafka 重复命令由数据库 CAS 去重；非法/无法反序列化的命令进入 DLT。
  - **恢复边界以 AgentScope 已持久化的 AgentState 为准**，不能承诺任意 token 级恢复。
  - 有副作用的工具必须使用 `runId + toolCallId` 幂等键，或进入人工审批；否则重试可能重复写数据。
- **优雅下线**：收到 SIGTERM 后 Consumer 停止拉取新命令（`pause`/停止容器），等待进行中 run 在 `shutdown-grace` 内完成；未完成则释放租约且不提交对应 offset，由 Reaper 重新投递；部署侧配置足够的 `terminationGracePeriodSeconds`。
- **部署建议**：Kafka 集群 ≥ 3 broker、副本数 ≥ 3、`min.insync.replicas=2`、`unclean.leader.election.enable=false`；开启 JMX/指标监控 consumer lag 与生产端错误。

#### 5.3.4 为什么是 Kafka，不是 Redis Streams / Temporal

- **持久化与可靠性**：Kafka 采用磁盘日志 + 多副本 ISR + `acks=all` + 幂等生产者，leader 切换有明确一致性保证；Redis Streams 以内存为主，持久化依赖 AOF/RDB（存在刷盘窗口与 failover 丢数据风险），没有 ISR/quorum 语义。不能因为“当前是单服务”就降低持久化与故障恢复要求。
- **消费模型与重放**：Kafka 的分区有序、offset 重放、consumer group、保留策略适合任务队列与每 run 事件日志；Redis Streams 的消费组更偏轻量，持久化与多实例运维保障弱于 Kafka。
- **运维与生态**：Kafka 的 lag 监控、DLQ、Topic 管理、跨团队事件总线扩展更成熟；本地开发用 Docker Compose 启动 Kafka 后门槛可控。
- **为什么不用 Redis**：活跃 run、租约、取消、幂等全部可由数据库承担（数据库本就是事实源），队列和事件日志交给 Kafka；去掉 Redis 减少中间件数量与一致性问题。
- **Temporal**：提供完整 durable workflow，但引入独立集群、编程模型和运维复杂度；本项目用“run 表 + Kafka 命令/事件 + AgentState checkpoint + DB 租约”即可覆盖长任务恢复的主要场景。
- **微服务拆分**：API 与 Worker 先同制品、不同 profile；等负载或团队边界真正需要时再拆。

---

### 5.4 会话消息、AgentState 与保留策略

**分层原则（吸收 caigou 的正确部分）：**

- `agentscope_sessions`：Agent 上下文/摘要，模型执行的事实源。
- `conversation_message`：用户/助手消息流水，只用于历史回放和审计，不直接回灌模型。
- `agent_run`：编排状态，不是对话内容。
- `agent_run_event`（可选）：只存关键事件（状态变更、工具调用、审批），**不存每个 token**，避免写放大。

**落地：**

- 新增 `org.example.scaffold.session`：
  - `ConversationMessage`、`ConversationMessageStore`；
  - `JdbcConversationMessageStore`（现有 `JdbcTemplate` + `DataSource`）；
  - `ConversationMessageSql`（集中 SQL，`?` 占位符）；
  - `SessionRetentionService`（配置化保留天数，清理过期消息、run、事件）。
- 复用 `SensitiveTextCipher` 加密消息正文与附件引用。
- `db/schema-sqlite.sql` 增加 `agent_run`、`conversation_message`，可选 `agent_run_event`；应用仍只校验不建表。`db/schema-mysql.sql` 同步维护作为未来切换 MySQL 的兼容脚本，但本地不启动 MySQL。
- Kafka Topic 由应用 `KafkaAdmin` 幂等创建；Docker Compose 只启动 Kafka，不负责数据库初始化。
- 不引入 MyBatis-Plus；不复制 caigou 中 `conversation_session/conversation_share` 等业务表 SQL。
- 保留当前 `TrimmingAgentStateStore`（它比 caigou 版本更完整地透传 versioning API）；只补 `SummaryMessageSanitizer` 的摘要清洗逻辑。

---

### 5.5 鉴权与身份

**最小实现：**

- `org.example.scaffold.auth`
  - `AuthProperties`（`enabled/mode=apikey|jwt|none`）；
  - `RequestIdentity`；
  - `IdentityProvider` SPI；
  - `ApiKeyIdentityProvider`（本地/测试）；
  - `AuthWebFilter`（WebFlux）。
- 保护：
  - `/api/chat/**`
  - `/api/model/config`
  - 历史消息、run 查询、cancel、stream。
- 校验：
  - run 所属 userId/tenant 与当前身份一致；
  - stream/cancel 不能只凭 runId 访问；
  - 生产 JWT 推荐 Spring Security OAuth2 Resource Server，不长期维护自写 JJWT 解析。
- EventSource 不能自定义 Authorization Header，生产可用 HttpOnly Cookie 或短时效 stream token；前端用 `fetch` 流式读取也可。

**不迁**：CAS、Aroute、平台 ADMIN/创建者角色、飞书/企微绑定。

---

### 5.6 可观测性

采纳 caigou 的 `TraceIds`、`ModelLatencyMiddleware` 思路，并补充 L3 指标：

- `traceId` 贯通 API -> run -> worker -> 模型/工具。
- 模型调用：`ttftMs`、`durationMs`、输入/输出 tokens、状态、模型名。
- Run：排队时长、执行时长、重试次数、取消率、失败率。
- Kafka 队列/事件：consumer lag、生产失败数、重试次数、DLT 数量、Topic 保留水位。
- SSE：活跃连接数、重放次数、游标过期次数、首事件延迟。
- Worker：租约超时、Reaper 回收次数、checkpoint 恢复次数。
- OTel 使用通用 OTLP endpoint/headers，不把 Langfuse 专用字段写进脚手架；需要 Langfuse 时由部署方配置 OTLP。
- 日志不输出用户正文、Prompt、API Key、密文；只输出 `traceId/runId/sessionId/status` 等低敏标识。

---

### 5.7 上下文压缩

- 保留 AgentScope 原生 `CompactionConfig`。
- 将当前硬编码阈值迁入配置（默认保持 30/10/2000，新增可选 `triggerTokens`）。
- 吸收 `SummaryMessageSanitizer` 与“压缩后保留上一份摘要”的观察中间件。
- 摘要提示词放 `classpath:prompts/compaction-summary.txt`，使用通用中文模板；删除采购字段、业务术语和排障专用文案。
- 不把 caigou 的 80/18/90000 固定常量作为通用默认值；只在文档中说明并行工具场景可调高消息触发阈值。

---

### 5.8 运行时韧性

- 参数化：
  - `modelTimeout`（默认 90s）
  - `modelMaxAttempts`（默认 2）
  - `toolTimeout`（默认 45s）
  - `toolMaxAttempts`（默认 1）
  - `pendingToolRecovery`（默认 true）
  - `iterationBudgetWarnRemaining`（默认 5，0 关闭）
- `RuntimeResilienceConfiguration` 实现 `AgentBuilderExtension`。
- `IterationBudgetMiddleware` 实现 `MiddlewareExtension`，提醒文案通用化、可配置。
- 与 L3 配合：
  - 模型/工具超时避免 Worker 无限挂起；
  - 重试与 run 重试分开：模型调用重试是调用级，run 重试是任务级；
  - 取消/超时后清理未闭合 tool_call，避免下一轮报错。

---

### 5.9 子 Agent 与工具 Schema

- 子 Agent：采纳“关闭开关”思路；`subagentsEnabled=false` 时显式 `disableSubagents()`；示例声明放 demo 层。
- 工具 Schema：`AvailableToolSchemaMiddleware` 作为可选中间件，等真实出现空枚举工具问题再引入。

---

### 5.10 模型路由与降级

- **不迁 `ModelRoutingService`、`AgentModelService`、平台档位表**。
- 保留当前数据库模型配置 + `ReloadableModel` 热刷新。
- 如果未来需要多模型，可增加最小 `ModelRouter` 接口，但实现放在业务/部署层，不进入核心脚手架。

---

### 5.11 Workspace、Skill、附件、沙箱

- Workspace/Skill：保留当前 `WorkspaceInitializer` + `ClasspathSkillRepository`；不迁 ke-aoe CLI、平台 Skill 表、按 agentId 物化目录。
- 附件：后续可选。先做 `UserInputResolver` + `AttachmentStorage` SPI + 本地存储；S3、POI/PDFBox 作为独立可选模块，不进入核心依赖。
- 沙箱：保留 AgentScope `LocalFilesystemSpec`/`DockerFilesystemSpec`；不迁 AgentLoop。若做本地沙箱 HTTP API，必须独立开关、强鉴权、路径/命令白名单、超时和审计。

---

### 5.12 明确不迁的业务/平台模块

- `biz/admin/architect/aroute/conversation/db/delegation/evolution/fast/fastlog/feishu/git/keones/knowledge/platform/procquery/rpc/tools/wecom`
- `infrastructure/admin/attachments(S3)/conversation/frontend`
- `auth/cas`、`auth/aroute`
- `jobs/CodeIndexWarmupJob`、`jobs/EvolutionReflectionJob`
- `AgentFactory` 中采购提示词/诊断路由/受众模板
- `OutputLeakGuard`、`ImProgressTracker`、渠道绑定
- 任何内部地址、凭据、默认密钥、业务配置

---

## 6. 数据模型与 Kafka 主题设计

### 6.1 数据库表

```text
agentscope_sessions       现有 AgentState/摘要（SDK 管理）
agentscope_permission_state  现有权限
agentscope_model_config   现有模型配置
agent_run                 新增：run 状态机、租约、重试、幂等键、取消标记、消息引用
conversation_message      新增：用户/助手消息流水（正文加密）
agent_run_event           可选：关键事件审计（工具/状态/审批），不存 token
```

关键约束：

- `agent_run.idempotency_key` 在用户维度唯一。
- `agent_run(session_id, active_key)` 唯一约束，用于保证单会话单活跃 run（活跃态 `'ACTIVE'`，终态 `NULL`）。
- `agent_run(session_id, status)` 索引，用于查询活跃 run。
- `agent_run(status, lease_until)` 索引，用于 Reaper 扫描过期租约。
- `conversation_message(session_id, created_at)` 索引，用于历史分页。
- 所有正文加密存储，日志不输出正文。

### 6.2 Kafka 主题

```text
agent.runs.commands         任务命令队列
  key = sessionId
  partitions = 6（可配）     replication = 3（生产）/ 1（本地 Compose）
  retention.ms = 7d          cleanup.policy = delete
  consumer group = agent-workers，手动提交 offset

agent.runs.events           每 run 事件日志
  key = runId
  partitions = 6（可配）     replication = 3（生产）/ 1（本地 Compose）
  retention.ms = 2h（可配）  cleanup.policy = delete，可配 retention.bytes 上限
  SSE 事件 id = {partition}:{offset}

agent.runs.commands.dlt     可选死信主题
  retention.ms = 14d，用于非法/无法反序列化命令
```

原则：

- **DB 是事实源**：run 状态、租约、最终消息、AgentState 以 DB 为准；Kafka 承载命令传输与事件日志，状态以 DB 对账为准。
- **至少一次投递 + DB CAS 幂等**：Kafka 重复命令不会导致重复执行；消费成功后再提交 offset。
- **事件聚合控制量级**：token 级增量按时间/字符阈值合并后写入 Kafka，具体间隔可配；Kafka 生产端再以 `linger.ms`/`batch.size` 批量发送。
- **保留窗口**：事件 Topic 按时间/大小保留（默认 2h，需大于典型 run 时长）；超出窗口的游标返回 `410`，前端读取 run 最终状态与历史消息，不做静默补全。
- **生产可靠性**：`acks=all`、`enable.idempotence=true`、`min.insync.replicas=2`、副本数 ≥ 3；本地 Compose 为单 broker、副本数 1，不能作为生产配置。
- **Topic 管理**：应用通过 `KafkaAdmin`/`NewTopic` 幂等创建；生产 broker 禁用自动建 topic；监控 consumer lag、生产失败与 DLT。

---

## 7. 架构合理性评估

### 7.1 为什么值得上 L3

长任务意味着：

- 执行时间可能超过 HTTP/网关超时；
- Pod 可能重启、发布、被驱逐；
- 工具可能有副作用，不能简单重跑；
- 用户可能刷新、切设备、稍后回来看；
- 企业需要审计、取消、重试和失败定位。

如果仍用 L1/L2 的“HTTP 连接直接驱动 Agent”，这些场景都会变成不可控的补丁。L3 的 run 状态机 + 队列 + checkpoint 是合理的最小解。

### 7.2 为什么是 Kafka，不是 Redis Streams/PubSub

- Kafka 是持久化、多副本、可重放的日志：ISR + `acks=all` + 幂等生产者能在 broker 故障切换时保证已确认消息不丢；分区内按 offset 有序，适合任务命令与每 run 事件日志。
- Redis Streams 更轻，但持久化依赖 AOF/RDB，故障切换存在丢失窗口，缺少 ISR/quorum 语义；不能用“当前是单服务”作为降低可靠性的理由。
- Redis Pub/Sub 不保留历史，无法做 `Last-Event-ID` 重放，更不能作为任务队列。
- Redis 的其他职责已由数据库 + Kafka 覆盖：活跃 run 用 DB 唯一约束，租约/取消/幂等用 DB 字段，因此不再引入 Redis。
- 本地通过 Docker Compose 启动 Kafka（KRaft 单节点）并等待健康检查通过，降低开发门槛；生产要求多 broker + 多副本。
- Kafka 概念（Topic/partition/offset/consumer group/lag）也为未来多订阅方、审计总线预留扩展点，但当前不做完整事件溯源。

### 7.3 为什么 WebFlux

- 与 AgentScope `Flux` 同构；
- SSE 长连接、取消、背压更自然；
- 避免未来 MVC -> WebFlux 的二次迁移；
- 但必须把 JDBC/阻塞调用隔离到 `boundedElastic`，否则 WebFlux 反而更危险。

### 7.4 为什么不是微服务

- API 和 Worker 共享 run 模型、事件协议、配置、构建产物；
- 先同制品不同 profile，部署简单，调试成本低；
- 当 Worker 负载、团队边界或发布节奏真正需要时再拆服务；
- 现在拆微服务会增加分布式事务、契约版本、链路排查成本，收益不足。

### 7.5 不过度设计的边界

- 不引入 Temporal/完整工作流引擎；
- 不引入 Redis（主链路不需要，避免多一个中间件与双写一致性）；
- 不做逐 token 落库（Kafka 事件增量做时间/字符聚合）；
- 不做完整事件溯源；
- 不做多智能体平台/模型路由；
- 不把附件、沙箱、技能平台塞进核心；
- 所有可选能力 `@ConditionalOnProperty`，默认不增加运行负担。

---

## 8. 开发方案与实施路线图

> 本章是经确认后的详细开发方案：明确目标包结构、接口契约、分阶段任务、配置项、测试与验收门槛。**当前仅写入方案，尚未开始编码。**

### 8.1 开发原则与完成定义（DoD）

**开发原则**

1. **主干始终可运行**：每个子阶段独立提交，结束时 `mvn -pl starter test` 全绿。
2. **先契约后实现**：`runtime.contract` 不依赖 `runtime` 实现；`chat`/`worker` 只依赖 `AgentRuntime` 契约与存储/队列/事件日志接口，不直接依赖 `HarnessAgent` 或 Kafka 客户端细节。
3. **DB 事实源、Kafka 持久化传输/事件日志**：run 状态、租约、最终消息、AgentState 在数据库；Kafka 承载任务命令与事件流；以数据库状态对 Kafka 对账（Reaper 重发滞留命令/过期租约），消费端以数据库 CAS 幂等；**不再引入 Redis**。
4. **单一执行内核**：AgentScope 为唯一 Agent 内核，Reactor 为唯一流抽象；不引入第二套 Agent 框架或工作流引擎。
5. **默认安全**：敏感配置只从环境变量/本地忽略文件注入；日志不输出用户正文、Prompt、API Key、密文；新增接口纳入鉴权与归属校验；Compose 凭据只放未提交的 `.env`。
6. **避免过度设计**：不拆微服务、不引 Temporal、不做逐 token 落库、不把附件/沙箱/技能平台塞进主链路；可选能力条件装配。
7. **向后兼容**：`/api/model/config` 路径与语义不变；现有 SQL 表只增不改；现有 43 个测试持续通过。
8. **外部依赖先于服务**：本地/测试统一用 Docker Compose 启动 Kafka，等待健康检查通过后再启动应用；数据库使用 SQLite，随应用启动；应用本身仍不自动建表、不自动建无配置约束的生产 Topic。

**DoD（每个子阶段均需满足）**

- 代码：中文注释、日志 `[tag]` 风格、`scaffold/demo` 分层符合 `AGENTS.md`；无明文密钥。
- 测试：单元/集成测试补齐；默认测试不依赖外部 Kafka/网络；`mvn -pl starter test` 全绿。
- 脚本：DDL 以 `db/schema-sqlite.sql` 为准同步更新，`db/schema-mysql.sql` 保持兼容；启动校验覆盖新表；Compose/profile 配置同步更新。
- 文档：更新 `README.md` 的接口、配置、数据库初始化、Docker Compose 启动顺序与部署注意事项；`application.yml` 只写无敏感默认值示例。
- 可观测：关键路径带 `traceId/runId` 日志与指标。
- 回滚：新能力可通过配置关闭，不破坏旧路径。

### 8.2 目标包结构与职责

```text
org.example.scaffold
├── common/crypto/                  SensitiveTextCipher（现有，复用）
├── config/                         AgentConfiguration（收敛为基础设施装配）
├── properties/
│   ├── AgentProperties             现有 demo.agent.*（扩展压缩/韧性配置）
│   ├── RunProperties               新增 demo.run.*（Kafka Topic/消费、租约/重试、事件聚合、SSE）
│   ├── AuthProperties              新增 demo.auth.*
│   ├── ObservabilityProperties     新增 demo.observability.*
│   └── RetentionProperties         新增 demo.retention.*
├── runtime/
│   ├── contract/
│   │   ├── ToolExtension
│   │   ├── MiddlewareExtension
│   │   ├── AgentBuilderExtension
│   │   ├── AgentRuntime
│   │   ├── AgentCommand
│   │   ├── AgentRuntimeEvent
│   │   └── RuntimeContextKeys（RuntimeContext 共享 key 常量）
│   ├── AgentFactory                收集 Extension + 默认 Builder 基线
│   ├── DefaultAgentRuntime         每 run 隔离 HarnessAgent、取消、资源释放
│   ├── AgentEventMapper            SDK AgentEvent -> AgentRuntimeEvent
│   └── RuntimeConfiguration
├── component/
│   ├── middleware/                 AuditLogMiddleware、StopOnAllDeniedMiddleware、IterationBudgetMiddleware
│   ├── resilience/                 RuntimeResilienceConfiguration
│   ├── compaction/                 CompactionConfiguration、SummaryMessageSanitizer、CompactionObservationMiddleware
│   └── tools/                      WorkspaceTools、DeleteNoteTool（保留为示例工具）
├── observability/                  TraceIds、TraceFilter、ModelLatencyMiddleware、OtelConfiguration、BaggageSpanProcessor
├── auth/                           RequestIdentity、IdentityProvider、ApiKeyIdentityProvider、AuthWebFilter
├── controller/
│   ├── model/                      ModelConfigController（现有）
│   ├── chat/                       ChatRunController + dto/*
│   └── advice/                     GlobalExceptionHandler
├── chat/
│   ├── run/                        ChatRunService、RunStateMachine
│   ├── event/                      RunEvent、RunEventType、RunEventPublisher、RunEventLog（接口）
│   ├── queue/                      RunQueue（接口）
│   ├── sse/                        RunSseService（Kafka 按 offset 重放 + tail + 心跳 + 410/终态兜底）
│   ├── worker/                     RunWorker、RunLeaseManager、RunReaper、WorkerLifecycle、RunCommandConsumer
│   └── memory/                     InMemoryRunQueue、InMemoryRunEventLog（本地/测试）
├── kafka/                          KafkaRunQueue、KafkaRunEventLog、KafkaTopicNames、KafkaConfiguration、KafkaTopicInitializer
├── persistence/
│   ├── run/                        AgentRunStore、JdbcAgentRunStore、AgentRunSql、AgentRunRecord
│   ├── message/                    ConversationMessageStore、JdbcConversationMessageStore、MessageSql
│   └── config/                     PersistenceConfiguration（现有）
├── session/                        SessionRetentionService
├── state/                          TrimmingAgentStateStore（现有）
├── model/                          ...（现有模型配置域）
└── workspace/                      WorkspaceInitializer（现有）
```

- `demo/` 层只放演示内容：示例工具 Bean、`reviewer` 子 Agent 声明（从 `AgentConfiguration` 迁出为 `AgentBuilderExtension`）、演示初始化与 `AgentDemoRunner`。
- 仓库根新增：`docker-compose.yml`（仅 Kafka KRaft）、`.env.example`（占位）、`scripts/dev-up.sh`（先启动 Kafka 并等待健康检查，再启动服务）；`starter/src/main/resources/application-docker.yml` 为 docker profile 示例（只覆盖 Kafka 地址，不切换 SQLite 数据源）。
- 契约层的 `RuntimeContext` 直接使用 `io.agentscope.core.agent.RuntimeContext`，只定义共享 key 常量，不自造上下文对象。
- 中间件接口沿用 AgentScope 2.0.5 的 `io.agentscope.core.middleware.MiddlewareBase`，事件类型为 `io.agentscope.core.event.AgentEvent`。

### 8.3 接口与数据契约

#### 8.3.1 Run API

| 方法与路径 | 说明 | 成功响应 | 主要错误 |
| --- | --- | --- | --- |
| `POST /api/chat/runs` | 创建 run：校验、幂等、单会话活跃检查、写用户消息、入队 | `202` 新建 / `200` 幂等命中：`{runId, sessionId, status, streamUrl, createdAt}` | `400` 参数/超长、`401`、`409` 会话已有活跃 run 或幂等键冲突、`503` 入队失败 |
| `GET /api/chat/runs/{runId}` | 查询 run 状态与结果引用 | `200` `RunResponse` | `404` 不存在或非本人 |
| `GET /api/chat/runs/{runId}/stream` | SSE 订阅与断点续流 | `200` `text/event-stream` | `404`、`410` 游标过期、`401` |
| `POST /api/chat/runs/{runId}/cancel` | 显式取消 run | `202` 已受理 / `200` 已终态 | `404` |
| `GET /api/chat/sessions/{sessionId}/messages?before=&limit=` | 历史消息游标分页（默认 20，上限 100） | `200` `{items, nextBefore}` | `404`/`403` |

创建请求示例：

```json
{
  "sessionId": "s-123",
  "input": "帮我总结这份文档",
  "idempotencyKey": "client-uuid-optional"
}
```

规则：

- run 状态枚举：`QUEUED / RUNNING / COMPLETED / FAILED / CANCELLED`；`WAITING_APPROVAL` 仅在 Phase 3 启用 HITL 时加入。
- `idempotencyKey` 为空时服务端生成；同一用户同一 key 且请求一致的重复提交返回已有 run（`200`）；同 key 不同 session/input 返回 `409`。
- 同一 session 仅允许一个活跃 run（`QUEUED/RUNNING`），由 DB 唯一约束 `(session_id, active_key)` 保证，冲突返回 `409` 并在错误体携带 `activeRunId`。
- 输入长度上限 `demo.run.max-input-chars`（默认 8000），超限 `400`。
- run 所有权校验：查询/订阅/取消/历史必须校验 `userId` 归属；不一致按 `404` 处理，避免枚举。
- 入队处理：DB 事务写 run + 用户消息后，同步 produce 命令到 Kafka（`acks=all`，带超时）；produce 失败时 CAS 将 run 标记 `FAILED / ENQUEUE_FAILED` 并返回 `503`，避免 `QUEUED` 悬挂；若在 produce 前进程崩溃，由 Reaper 扫描滞留 `QUEUED` run 重发命令。
- 取消接口幂等：已终态返回 `200`；`QUEUED` 直接 `CANCELLED`；`RUNNING` 仅写 `cancel_requested=1`，由 Worker 收敛并返回 `202`。

#### 8.3.2 SSE 事件协议

| event | id | data | 说明 |
| --- | --- | --- | --- |
| `run_started` | `{partition}:{offset}` | `{runId, sessionId, traceId}` | Worker 领取并进入 `RUNNING` 后发送 |
| `thinking` | `{partition}:{offset}` | `{delta}` | 思考增量（模型支持时发送） |
| `content` | `{partition}:{offset}` | `{delta}` | 正文增量 |
| `tool_start` | `{partition}:{offset}` | `{toolCallId, name}` | 工具调用开始 |
| `tool_end` | `{partition}:{offset}` | `{toolCallId, name, state, durationMs}` | 工具调用结束 |
| `run_completed` | `{partition}:{offset}` | `{status, usage, outputMessageId}` | 正常终态 |
| `run_failed` | `{partition}:{offset}` | `{code, message}` | 安全错误信息，不含堆栈/密钥 |
| `run_cancelled` | `{partition}:{offset}` | `{reason}` | 取消终态 |

约定：

- SSE `id` 直接使用 Kafka 事件记录的 `{partition}:{offset}`（partition 由 runId 确定，offset 在分区内单调递增），不额外维护 `seq` 双标识；事件记录 key 为 runId，value 为 `RunEvent` JSON（含类型与字段）。
- 心跳使用 SSE 注释行 `: heartbeat`（无 `id`，不写入 Kafka，不更新客户端 `Last-Event-ID`），间隔 `demo.run.sse-heartbeat`（默认 15s）。
- 续流：优先 `Last-Event-ID` 请求头，兼容 `?lastEventId=` 查询参数（原生 `EventSource` 无法自定义请求头）；服务端校验 partition 与计算值一致后 `seek(offset)` 从该记录之后读取；若无游标则从分区当前末尾/该 run 起始位置开始（按 run 尚未结束或已终态决定，避免重放全历史）。
- 游标过期：`lastEventId` 早于事件 Topic 对应分区最早可用 offset（已被保留策略清理）时返回 `410 Gone`；若 run 已终结但事件已过期，同样返回 `410`，客户端改查 `GET /api/chat/runs/{runId}` 或历史消息，**不静默漏事件**；格式非法返回 `400 INVALID_EVENT_CURSOR`。
- 断开语义：客户端断开只取消 Kafka 消费订阅，不改变 run 状态；停止生成必须调用独立 cancel 接口。
- 终态兜底：SSE tail 循环空闲检查时（默认 5s）核对 DB run 状态；若 DB 已终态但事件日志缺少终态事件（覆盖 Worker 在“DB 提交后、produce 终态事件前”崩溃的窗口），补发一条合成终态事件后结束流。
- SSE 在事件流开始前出错返回普通 HTTP 错误 JSON（`401/404/410/400`）；开始后错误通过 `run_failed` 事件表达。

#### 8.3.3 统一错误响应

```json
{
  "code": "RUN_ALREADY_ACTIVE",
  "message": "当前会话已有运行中的任务",
  "traceId": "8f2c..."
}
```

`GlobalExceptionHandler` 映射：

- `IllegalArgumentException` / Bean Validation 失败 → `400 INVALID_ARGUMENT`
- `ResponseStatusException` → 保留原状态码
- 自定义 `ApiException(code, status)` → 对应状态码
- 其他异常 → `500 INTERNAL_ERROR`（不返回异常类名与堆栈，日志记录 `traceId`）
- 常用业务码：`RUN_NOT_FOUND`、`RUN_ALREADY_ACTIVE`、`IDEMPOTENCY_CONFLICT`、`INVALID_EVENT_CURSOR`、`EVENT_CURSOR_EXPIRED`、`AUTH_REQUIRED`、`AUTH_FORBIDDEN`、`RUNTIME_UNAVAILABLE`

#### 8.3.4 Run 状态机

| 当前状态 | 触发 | 目标状态 | 条件与动作 |
| --- | --- | --- | --- |
| — | 创建 run | `QUEUED` | 事务写 run（`active_key='ACTIVE'`）+ 用户消息，提交后 produce 命令到 `agent.runs.commands` |
| `QUEUED` | Worker 消费命令并领取（DB CAS） | `RUNNING` | `attempt + 1`，写 `lease_owner/lease_until`，produce `run_started` 事件 |
| `QUEUED` | cancel | `CANCELLED` | 清 `active_key`，直接终态，不执行；produce `run_cancelled`；后续命令消费时忽略并提交 offset |
| `RUNNING` | Worker 正常完成 | `COMPLETED` | CAS 校验 `lease_owner + attempt`，保存助手消息并更新 `output_message_id`/`usage`，清 `active_key`；produce `run_completed`；提交 offset |
| `RUNNING` | 异常 / 重试耗尽 / 超时 | `FAILED` | CAS 落终态，保存已产生的部分输出（如有），写 `error_code`，清 `active_key`；produce `run_failed`；提交 offset |
| `RUNNING` | cancel 生效 | `CANCELLED` | 写 `cancel_requested=1`；Worker ≤ 1s 检出并调用 `AgentRuntime.cancel(runId)`，保存部分输出，CAS 落 `CANCELLED` 并清 `active_key`；produce `run_cancelled`；提交 offset |
| `RUNNING` | 租约过期且 `attempt < max_attempts` | `QUEUED` | Reaper 扫描 DB，CAS 释放租约并重新入队（清 `lease_owner/lease_until`，保留 `active_key`），重新 produce 命令；旧 Worker 因 CAS/fencing 失败中止 |
| `RUNNING` | 租约过期且 `attempt >= max_attempts` | `FAILED` | CAS 落终态，错误码 `LEASE_EXPIRED_MAX_ATTEMPTS`，清 `active_key`；produce `run_failed` |
| `QUEUED` | 滞留超阈值（如 30s） | `QUEUED` | Reaper 重新 produce 命令（覆盖 DB 提交后 produce 前崩溃窗口）；重复命令由 DB CAS 幂等 |
| `WAITING_APPROVAL` | 审批通过 / 拒绝（Phase 3 可选） | `RUNNING` / `CANCELLED` | 仅启用 HITL 时存在 |

所有状态更新使用 DB CAS：`UPDATE agent_run SET ... WHERE run_id = ? AND status = ? [AND lease_owner = ? AND attempt = ?]`；受影响行数为 0 表示竞争失败，Worker 必须中止本地执行并取消后续事件发布，防止僵尸 Worker 重复写状态。`attempt` 同时作为 fencing token。

### 8.4 分阶段开发任务（WBS）

#### Phase 0：架构决策与契约冻结（粗估 0.5–1 人日）

| 编号 | 任务 | 产出/落点 | 验收 |
| --- | --- | --- | --- |
| T0.1 | 编写 ADR | `docs/adr/0001-webflux-and-l3-run-architecture.md`：WebFlux、L3-lite、Kafka/DB 职责与对账机制、`api/worker/all` profile、事件保留窗口、错误码、Docker Compose 只启动 Kafka 的启动约定、SQLite 作为默认数据库的取舍 | ADR 评审通过 |
| T0.2 | 冻结接口与事件契约 | 第 8.3 节定稿；README 增加目标架构图与 Compose 启动流程图 | 无待定契约项 |
| T0.3 | 依赖与版本预检 | `mvn dependency:tree` 确认 Reactor、OTel、`spring-kafka`、`reactor-kafka` 与 AgentScope 2.0.5 / Spring Boot 3.1.12 兼容；确认 AgentScope `MiddlewareBase` / `RuntimeContext` / `AgentEvent` / `HarnessAgent` 取消与 Builder API | 兼容性结论写入 ADR；Kafka 版本 3.7+（KRaft 模式），本地与生产配置边界明确 |
| T0.4 | 建立回归基线 | 记录现有 43 个测试与 `/api/model/config` 行为；确认本机 Docker/Compose 可用 | 作为后续回归基准 |

#### Phase 1A：运行时扩展契约与 Runtime 门面（粗估 2–3 人日）

目标：完成 `runtime.contract` + `AgentFactory` + `DefaultAgentRuntime` + `AgentEventMapper`，把 `AgentConfiguration` 的装配收敛为 Extension 驱动。

| 编号 | 任务 | 落点 | 说明 |
| --- | --- | --- | --- |
| T1A.1 | 定义扩展契约 | `scaffold/runtime/contract/` | `ToolExtension#register(Toolkit)`；`MiddlewareExtension#middleware()`（返回 `MiddlewareBase`）；`AgentBuilderExtension#extend(HarnessAgent.Builder)`；`AgentRuntime#stream(AgentCommand)` / `#cancel(runId)`；`AgentCommand(runId, sessionId, userId, input, traceId)`；sealed `AgentRuntimeEvent`（`Start`/`Thinking`/`ThinkingEnd`/`Content`/`ToolStart`/`ToolEnd`/`End`/`Error`） |
| T1A.2 | AgentFactory | `scaffold/runtime/AgentFactory.java` | 收集 Spring 的 `List<ToolExtension>`、`List<MiddlewareExtension>`、`List<AgentBuilderExtension>`（按 `@Order` 排序）注入 `Toolkit`/`Builder`；封装默认 Builder 基线（模型、状态、工作区、压缩、记忆、技能、子 Agent、计划模式、文件系统），**不含业务提示词**；每次 `create(AgentCommand)` 返回独立 `HarnessAgent` |
| T1A.3 | 装配收敛与示例迁出 | `scaffold/config/AgentConfiguration.java`、`demo/` | 示例工具/中间件继续保留为 Bean，但通过 Extension Bean 注册；`reviewer` 子 Agent 声明迁到 `demo` 作为 `AgentBuilderExtension`；`AgentConfiguration` 只保留基础设施装配 |
| T1A.4 | AgentEventMapper | `scaffold/runtime/AgentEventMapper.java` | SDK `AgentEvent` 映射为稳定 `AgentRuntimeEvent`；未知事件忽略并记 debug 日志；映射过程不记录正文 |
| T1A.5 | DefaultAgentRuntime | `scaffold/runtime/DefaultAgentRuntime.java` | 每 run 独立 `HarnessAgent`；`Flux.usingWhen` 释放资源；初始化/模型调用等阻塞操作 `subscribeOn(Schedulers.boundedElastic())`；维护 active execution 表支持 `cancel(runId)`；同一 session 并发调用返回明确错误；冷流按事件顺序推送 |
| T1A.6 | Demo 接入 | `demo/runner/AgentDemoRunner.java` | 改为注入 `AgentRuntime`，订阅事件流打印（复用 `EventPrinter` 展示逻辑） |
| T1A.7 | 边界测试 | `starter/src/test/java/org/example/scaffold/runtime/RuntimeBoundaryTest.java` | 反射/类路径扫描校验：`runtime.contract` 不得依赖 `runtime` 实现；`runtime` 不依赖 `chat`/`controller`；`demo` 只依赖契约 |

测试清单：`AgentFactoryTest`（Extension 收集顺序与生效、默认基线完整）、`AgentEventMapperTest`（各事件映射与未知事件）、`DefaultAgentRuntimeTest`（正常完成、取消、并发保护、资源释放，使用假模型不访问网络）。

验收：不引入 WebFlux/Kafka 新依赖（Reactor `Flux` 已随 AgentScope 传递）；业务扩展只需新增 Extension Bean；现有演示行为一致；原 43 个测试通过。

#### Phase 1B：韧性与压缩治理（粗估 1.5–2 人日）

| 编号 | 任务 | 落点 | 说明 |
| --- | --- | --- | --- |
| T1B.1 | 韧性配置项 | `properties/AgentProperties`（或 `ResilienceProperties`，前缀 `demo.agent.resilience`） | `modelTimeout=90s`、`modelMaxAttempts=2`、`toolTimeout=45s`、`toolMaxAttempts=1`、`pendingToolRecovery=true`、`iterationBudgetWarnRemaining=5`、提醒文案可配置 |
| T1B.2 | 韧性 Extension | `component/resilience/RuntimeResilienceConfiguration.java` | 实现 `AgentBuilderExtension`，按 2.0.5 实际 Builder API 配置超时/重试与待处理工具恢复；配置关闭时不生效 |
| T1B.3 | 轮次预算中间件 | `component/middleware/IterationBudgetMiddleware.java` | 实现 `MiddlewareBase`；剩余迭代次数 ≤ 阈值时向当次模型输入注入临时提醒（不持久化）；提醒文案默认通用中文，不含业务术语 |
| T1B.4 | 压缩配置化 | `component/compaction/CompactionConfiguration.java` | 封装 `CompactionConfig`：`triggerMessages=30`、`keepMessages=10`、`truncateArgs=2000`、可选 `triggerTokens`、`flushBeforeCompact`/`offloadBeforeCompact` 全部从配置读取，默认值保持现状 |
| T1B.5 | 摘要清洗 | `component/compaction/SummaryMessageSanitizer.java` | 抽取 `<summary>...</summary>` 内容、处理固定前缀、判定空摘要 |
| T1B.6 | 压缩观察中间件 | `component/compaction/CompactionObservationMiddleware.java` | 压缩后清洗摘要并保留上一份摘要（限长可配）；若 2.0.5 无合适压缩钩子，则降级为在事件流中观察与记录，不阻断主流程 |
| T1B.7 | 子 Agent 关闭开关 | `runtime/AgentFactory` 默认基线 | `demo.agent.subagents-enabled=false` 时显式调用 `builder.disableSubagents()`；开启时保留 demo 声明 |

测试清单：`RuntimeResilienceConfigurationTest`（配置绑定与默认值）、`IterationBudgetMiddlewareTest`（阈值内注入、超阈值不注入、不污染持久化输入）、`CompactionSummaryTest`（摘要提取、空摘要、保留上一摘要、限长截断、开关）。

验收：默认配置下压缩/记忆行为与当前一致；超时/重试全部可配；无业务提示词进入脚手架。

#### Phase 1C：可观测性（粗估 1–1.5 人日）

| 编号 | 任务 | 落点 | 说明 |
| --- | --- | --- | --- |
| T1C.1 | TraceIds | `observability/TraceIds.java` | 解析优先级：`traceparent` → `X-Trace-Id` → `X-Request-Id` → 活动 Span → 随机 32 位 hex；过滤非法值与全零 |
| T1C.2 | TraceFilter | `observability/TraceFilter.java` | Phase 1 仍为 MVC：`OncePerRequestFilter` 写 MDC/request attribute/响应头 `X-Trace-Id`；Phase 2A 切 WebFlux 时改为 `WebFilter` + Reactor Context，复用 `TraceIds` |
| T1C.3 | 模型耗时中间件 | `observability/ModelLatencyMiddleware.java` | 实现 `MiddlewareExtension` 并以最高优先级注册；在 `onModelCall` 记录 `traceId/sessionId/model/ttftMs/durationMs/tokens/status`；`RuntimeContext` 传递单次调用状态；禁止输出消息正文与密钥 |
| T1C.4 | 指标门面 | `observability/AgentMetrics.java` | 使用 Micrometer `MeterRegistry` 记录 `agent.model.duration`、`agent.model.ttft`、`agent.run.duration`；无 `MeterRegistry` 时安全降级 |
| T1C.5 | OTel 通用配置 | `observability/OtelConfiguration.java` | `@ConditionalOnProperty(prefix="demo.observability.otel", name="enabled", havingValue="true")`；标准 OTLP HTTP endpoint/headers 从配置或环境变量读取；注册 `OtelTracingMiddleware::new` 为 `MiddlewareExtension`；**不写死 Langfuse 路径与 publicKey/secretKey**；默认关闭/noop |
| T1C.6 | 日志规范 | `observability` 与现有组件 | 关键日志带 `[traceId=...]` 或 MDC；审计日志脱敏 |

测试清单：`TraceIdsTest`、`TraceFilterTest`、`ModelLatencyMiddlewareTest`（正常/异常/取消/首片计时，断言日志不含正文）、`OtelConfigurationTest`（开关、配置绑定、默认 noop）。

验收：未开启 OTel 时零额外开销；模型调用有耗时日志；不绑定厂商字段。

#### Phase 2A：WebFlux 迁移 + 鉴权 + 全局异常 + Run/Message 存储（粗估 2–3 人日）

| 编号 | 任务 | 落点 | 说明 |
| --- | --- | --- | --- |
| T2A.1 | Web 栈迁移 | `starter/pom.xml` | 移除 `spring-boot-starter-web`，引入 `spring-boot-starter-webflux`；保留 `validation`；测试引入 `reactor-test`；数据库继续使用现有 SQLite 驱动，不新增 MySQL 驱动 |
| T2A.2 | 阻塞调用隔离 | `ModelConfigController` 及后续 controller | JDBC/加解密等阻塞调用统一 `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`，禁止在 Netty 事件循环执行 JDBC |
| T2A.3 | 控制器测试迁移 | `ModelConfigControllerTest` | MockMvc → WebTestClient，原断言全部保留 |
| T2A.4 | 全局异常处理 | `controller/advice/GlobalExceptionHandler.java` | 统一错误体 `{code, message, traceId}`；`ResponseStatusException` 保留状态码；收敛 `ModelConfigController` 局部 `@ExceptionHandler` |
| T2A.5 | 最小鉴权 | `properties/AuthProperties`、`auth/*` | `demo.auth.enabled=false` 默认关闭；`mode=apikey` 时由 `AuthWebFilter`（`WebFilter`）校验 `Authorization: Bearer`/`X-API-Key`，密钥从环境变量注入，常量时间比较；公开路径白名单（如健康检查）；`RequestIdentity(userId, roles)` 写入 exchange 属性；`IdentityProvider` SPI 为 JWT/OAuth2 Resource Server 预留；不迁 CAS/Aroute |
| T2A.6 | 新增数据库表 | `db/schema-sqlite.sql`（主）、`db/schema-mysql.sql`（兼容） | 新增 `agent_run`、`conversation_message` 及索引/唯一约束（字段见下）；SQLite 为默认运行时脚本 |
| T2A.7 | 启动表校验 | `persistence/config` 校验逻辑 | 启动校验覆盖新表，缺表快速失败并提示初始化脚本 |
| T2A.8 | Run 持久化 | `persistence/run/*` | `AgentRunRecord`、`AgentRunStore`、`JdbcAgentRunStore`、`AgentRunSql`（`?` 占位符）；实现 CAS 状态更新、租约续期/释放、幂等键查询、按 session 查询活跃 run |
| T2A.9 | 消息持久化 | `persistence/message/*` | `ConversationMessage`、`ConversationMessageStore`、`JdbcConversationMessageStore`、`MessageSql`；正文经现有 `SensitiveTextCipher` 加解密；沿用 `JdbcTemplate` + `DataSourceTransactionManager` |
| T2A.10 | 状态机 | `chat/run/RunStateMachine.java` | 纯 Java 转换校验；穷举允许的 from→to；非法转换抛异常并记录日志 |

`agent_run` 字段：

```text
run_id              VARCHAR(64)  主键
session_id          VARCHAR(191) NOT NULL
user_id             VARCHAR(191) NOT NULL
status              VARCHAR(24)  NOT NULL
active_key          VARCHAR(16)                  -- 活跃态 'ACTIVE'，终态 NULL
input_message_id    VARCHAR(64)
output_message_id   VARCHAR(64)
error_code          VARCHAR(64)
error_message       VARCHAR(512)
attempt             INT NOT NULL DEFAULT 0
max_attempts        INT NOT NULL DEFAULT 3
lease_owner         VARCHAR(128)
lease_until         BIGINT
cancel_requested    TINYINT NOT NULL DEFAULT 0
idempotency_key     VARCHAR(128) NOT NULL
trace_id            VARCHAR(64)
usage_json          TEXT
created_at          BIGINT NOT NULL
started_at          BIGINT
finished_at         BIGINT
updated_at          BIGINT NOT NULL
UNIQUE (user_id, idempotency_key)
UNIQUE (session_id, active_key)
INDEX  (session_id, status)
INDEX  (status, lease_until)
```

`conversation_message` 字段：

```text
message_id          VARCHAR(64)  主键
session_id          VARCHAR(191) NOT NULL
run_id              VARCHAR(64)
user_id             VARCHAR(191) NOT NULL
role                VARCHAR(16)  NOT NULL        -- USER / ASSISTANT
content_encrypted   TEXT NOT NULL                -- ENC1: 密文
content_type        VARCHAR(32)  DEFAULT 'text'
metadata_json       TEXT                         -- usage/model 摘要，不放密钥与正文
created_at          BIGINT NOT NULL
INDEX  (session_id, created_at)
INDEX  (run_id)
```

> SQLite 为默认运行时脚本，保持与现有脚本一致的列类型风格；`schema-mysql.sql` 同步维护但本地不启动 MySQL；所有 DDL 使用 `IF NOT EXISTS` 保证可重复执行。

测试清单：`RunStateMachineTest`、`JdbcAgentRunStoreTest`（SQLite 临时库：CAS、租约、幂等唯一约束、活跃 run 查询）、`JdbcConversationMessageStoreTest`（加解密回环、游标分页）、`AuthWebFilterTest`、`GlobalExceptionHandlerTest`、WebFlux 下模型配置接口回归。

验收：WebFlux 下现有接口与 43 个测试等价通过；鉴权默认关闭时行为不变；新脚本可重复执行且缺表启动快速失败。

#### Phase 2B：Run API + Worker + Kafka + Docker Compose（粗估 3.5–4.5 人日）

| 编号 | 任务 | 落点 | 说明 |
| --- | --- | --- | --- |
| T2B.1 | Kafka/Compose 依赖与启动编排 | `starter/pom.xml`、根 `docker-compose.yml`、`.env.example`、`scripts/dev-up.sh`、`application-docker.yml` | 引入 `spring-kafka` 与 `reactor-kafka`（版本兼容性由 T0.3 确认）；Compose **只编排 Kafka**（KRaft 单节点，健康检查、命名卷），不启动 MySQL；`.env` 忽略提交、提供占位 `.env.example`；`dev-up.sh` 执行 `docker compose up -d --wait` 等待 Kafka 健康后再启动服务（`docker` profile）。数据库始终使用 SQLite，`docker` profile 只覆盖 Kafka 地址；凭据只从环境变量注入 |
| T2B.2 | Kafka Topic 与配置 | `kafka/KafkaTopicNames.java`、`kafka/KafkaConfiguration.java`、`kafka/KafkaTopicInitializer.java`、`properties/RunProperties.java` | Topic 常量：`agent.runs.commands`、`agent.runs.events`、`agent.runs.commands.dlt`；`KafkaAdmin`/`NewTopic` 按配置创建分区与副本（本地 1、生产 ≥3）；生产端 `acks=all`、`enable.idempotence=true`、重试上限、压缩；消费端 `enable.auto.commit=false`、`AckMode.MANUAL_IMMEDIATE`、`max.poll.records=1`、可配并发；Topic 保留时间/大小配置；生产 broker 禁用自动建 Topic |
| T2B.3 | 队列接口与 Kafka 实现 | `chat/queue/RunQueue.java`、`kafka/KafkaRunQueue.java`、`chat/worker/RunCommandConsumer.java` | 命令 key=`sessionId`，payload 只含 `{runId, sessionId, traceId, commandType}`；produce 等待 metadata 并设置超时；消费手动提交 offset，支持暂停/恢复拉取；非法/无法反序列化命令转 DLT |
| T2B.4 | 事件日志接口与 Kafka 实现 | `chat/event/RunEventLog.java`、`kafka/KafkaRunEventLog.java` | `append(RunEvent)` 返回 `EventCoordinate(partition, offset)`；key=`runId`；`readAfter(coordinate)`/`tail`；查询分区 `earliestOffset/latestOffset` 判定 410；SSE 订阅取消时及时关闭 consumer；事件内容含用户增量正文，Kafka Topic 需 ACL/隔离，日志不打印正文 |
| T2B.5 | 内存实现 | `chat/memory/InMemoryRunQueue.java`、`chat/memory/InMemoryRunEventLog.java` | 有界（最大事件数/字节）+ 保留窗口清理；仅测试/本地使用，类注释明确限制；`demo.run.queue=kafka\|memory`、`demo.run.event-log=kafka\|memory`，默认 `kafka`，测试显式 `memory` |
| T2B.6 | Run 服务 | `chat/run/ChatRunService.java` | 创建：参数校验、幂等检查、DB 唯一约束保证单会话单活跃 run、事务写 run（`active_key='ACTIVE'`）与用户消息、produce 命令；produce 失败 CAS 标记 `FAILED / ENQUEUE_FAILED` 并返回 503；查询；取消（`QUEUED` 直接 `CANCELLED` 并 produce 终态事件，`RUNNING` 写 `cancel_requested=1`）；历史消息分页；全部做归属校验 |
| T2B.7 | Run 控制器 | `controller/chat/ChatRunController.java`、`controller/chat/dto/*` | 实现 8.3.1 的创建/查询/取消/历史接口；只做协议与校验；阻塞 service 调用走 `boundedElastic` |
| T2B.8 | Worker 主流程 | `chat/worker/RunWorker.java`、`chat/event/RunEventPublisher.java` | `demo.run.role=worker\|all` 时启用；消费命令 → DB CAS `QUEUED→RUNNING`（`attempt+1`、写租约；已终态/已被领取/attempt 超限则忽略并提交 offset）→ 解密输入消息 → `AgentRuntime.stream` → 事件映射 `RunEvent` 并聚合 produce → 终态落库 + 保存消息 + produce 终态事件 → 手动提交 offset；执行使用独立调度器，不占用 Kafka 消费线程与 Netty 事件循环 |
| T2B.9 | 事件聚合与发布 | `chat/event/RunEventPublisher.java`、`kafka/KafkaRunEventLog.java` | `content`/`thinking` 按时间窗口（默认 80ms）与字符阈值（默认 512）合并后 produce；状态/工具事件立即发送；produce 失败有限重试并记录指标，终态事件失败由 SSE 终态兜底 |
| T2B.10 | 租约管理 | `chat/worker/RunLeaseManager.java` | 执行期间定时 CAS 续租（校验 `lease_owner + attempt`）；续租失败或 CAS 失败立即取消本地执行流（fencing，防僵尸 Worker 与同会话新 Worker 并发写 AgentState） |
| T2B.11 | Reaper 对账与 DLT | `chat/worker/RunReaper.java`、Kafka 错误处理配置 | 定时扫描 DB：`RUNNING` 且租约过期 → `attempt < max_attempts` 时回 `QUEUED` 重新 produce 命令，否则 `FAILED / LEASE_EXPIRED_MAX_ATTEMPTS`；滞留 `QUEUED` 超阈值重新 produce；非法命令发送 `agent.runs.commands.dlt`；CAS + 重复命令忽略保证幂等 |
| T2B.12 | 优雅下线 | `chat/worker/WorkerLifecycle.java` | 收到停机信号后暂停 consumer、停止拉取新命令；等待进行中 run 在 `shutdown-grace` 内完成；未完成则释放租约且不提交 offset，由 Kafka rebalance 与 Reaper 重新投递 |
| T2B.13 | 运行指标 | `observability/RunMetrics.java` | `agent.run.created/completed/failed/cancelled`、排队/执行时长、重试次数、Reaper 回收次数、Kafka 生产失败/DLT 数、consumer lag、最老 QUEUED 年龄；日志带 `runId/traceId` |
| T2B.14 | Run 配置绑定 | `properties/RunProperties.java` | Topic 名、分区/副本、consumer 并发、事件聚合窗口/字符、Kafka 保留时间、租约与续租间隔、最大尝试次数、run 超时、停机宽限等，带 `@Validated` 校验 |
| T2B.15 | 超时与取消执行 | `RunWorker`、`DefaultAgentRuntime` | run 级超时触发取消并落 `FAILED / RUN_TIMEOUT`；Worker 每 ≤ 1s 轮询 DB `cancel_requested`，调用 `AgentRuntime.cancel(runId)` 并落 `CANCELLED`；取消/失败时保存已产生的非空部分输出 |
| T2B.16 | Kafka 集成测试 | `starter/src/test/java/org/example/scaffold/kafka/*IT.java` | 通过环境变量/专用 profile 启用，依赖 T2B.1 Compose 中的真实 Kafka ≥ 3.7；覆盖 produce/consume、手动提交 offset、按 offset seek 重放、保留过期检测、DLT、重复消息；默认测试自动跳过 |

测试清单：`ChatRunServiceTest`（幂等、DB 活跃 run 冲突、produce 失败标记、取消标记、归属校验）、`ChatRunControllerTest`（WebTestClient：创建/查询/取消与错误码）、`RunWorkerTest`（假 `AgentRuntime` + 内存队列/事件日志 + SQLite：事件顺序与聚合、消息加密落库、终态、offset 提交、重复命令忽略、fencing）、`RunLeaseManagerTest`、`RunReaperTest`（租约过期重试、超过次数失败、滞留 QUEUED 重发、DLT）、`WorkerLifecycleTest`（优雅下线）、`RunEventPublisherTest`（聚合窗口与字符阈值）、`RunPropertiesTest`。

验收：通过 Compose 先启动 Kafka 再启动服务（SQLite 随应用启动）；单实例 API + Worker 跑通长任务；API 重启不丢 run；Worker 崩溃可被 Reaper 对账回收并重试；重复命令不重复执行；优雅下线不产生半写状态；Kafka 不可用时创建接口返回 `503 RUNTIME_UNAVAILABLE` 且无悬挂 run。

#### Phase 2C：SSE 订阅/重放/取消闭环 + 历史 + 保留（粗估 2–3 人日）

| 编号 | 任务 | 落点 | 说明 |
| --- | --- | --- | --- |
| T2C.1 | 事件 DTO | `chat/event/RunEvent.java`、`RunEventType.java` | 稳定 JSON 结构（见 8.3.2），不暴露 SDK 事件类 |
| T2C.2 | SSE 服务 | `chat/sse/RunSseService.java` | `Flux<ServerSentEvent<RunEvent>>`：归属校验 → 解析 `Last-Event-ID`（`partition:offset`）→ 校验 partition、offset 范围（过期 `410`）→ `seek` 重放 + tail → 心跳合并 → 定时 DB 终态兜底补发 → 结束；订阅取消只关闭 Kafka 读取，不影响 run |
| T2C.3 | SSE 控制器 | `controller/chat/ChatRunController#stream` | `produces = text/event-stream`；响应头 `Cache-Control: no-cache`、`X-Accel-Buffering: no`；流开始前错误返回普通 JSON 状态码 |
| T2C.4 | 取消链路闭环 | `ChatRunService`、`RunWorker` | QUEUED 取消直接终态 + `run_cancelled` 事件；RUNNING 取消写 `cancel_requested=1`，Worker ≤ 1s 检出并取消本地流；重复取消幂等 |
| T2C.5 | 历史消息接口 | `ChatRunController`、`ChatRunService` | 游标分页（`created_at + message_id`），解密返回，仅归属用户 |
| T2C.6 | 保留清理 | `session/SessionRetentionService.java`、`properties/RetentionProperties.java` | `demo.retention.enabled=false` 默认关闭；可配 cron、消息/run 保留天数、批大小；分批删除（以 SQLite 语法为主，MySQL 兼容脚本同步维护）；日志只记录清理数量 |
| T2C.7 | 并发与限流 | `RunProperties`、`ChatRunService`/过滤器 | 单用户活跃 run 上限、创建频率限制；超限 `429`；输入长度/消息数上限 |
| T2C.8 | 部署与启动文档 | `README.md` | Docker Compose 启动顺序（`docker compose up -d --wait` 后再启动服务）、`.env` 配置说明；SQLite 数据库文件初始化与备份；网关/代理关闭 buffering、调整 `proxy_read_timeout`、禁用 gzip；EventSource 与 fetch streaming 的鉴权差异与示例；Kafka 集群/副本/ISR/Topic 保留说明 |

测试清单：`RunSseServiceTest`（StepVerifier + 内存事件日志：按 offset 回放 + tail、`Last-Event-ID` 续传、心跳无 id、游标过期 410、断开不取消 run、终态兜底、事件过期但 run 终态返回 410）、`ChatRunControllerTest` SSE 切片、`RunWorkerCancelTest`（QUEUED/RUNNING 取消、幂等、部分输出保存）、`SessionRetentionServiceTest`（批量清理、开关关闭不执行）、`RunSseKafkaIT`（Compose 真实 Kafka 续流与重启场景，默认跳过）。

验收：满足第 9 节核心验收标准 1–8；页面刷新/断网可续流；取消语义明确；事件流过期后可查最终结果。

#### Phase 3：生产硬化与可选能力（粗估 3–5 人日，按需推进）

| 编号 | 任务 | 说明 |
| --- | --- | --- |
| T3.1 | 多实例验证 | 2 API + 2 Worker + 共享 Kafka（数据库默认 SQLite 同机文件，仅用于验证；生产多实例建议切换到 MySQL/PostgreSQL，脚本已兼容）；重连任意 API 实例按 offset 续流；验证租约时钟（使用 DB 时间或统一时间源，避免节点时钟漂移）；验证分区扩容与消费组 rebalance |
| T3.2 | 工具幂等 SPI | 基于 `runId + toolCallId` 的幂等键，写操作工具强制或可选；重试/恢复时避免重复副作用 |
| T3.3 | HITL / 审批（可选） | 启用 `WAITING_APPROVAL` 状态与审批接口；恢复流程与 AgentState checkpoint 验证 |
| T3.4 | 死信与告警 | 失败 run 查询、Kafka consumer lag/生产失败/DLT 告警、租约过期与 Reaper 回收率、SSE 连接数、事件 Topic 磁盘水位告警 |
| T3.5 | 按需可选能力 | 附件最小 SPI + 本地存储、工具 Schema 空枚举中间件、本地沙箱调试 API（独立开关 + 强鉴权 + 审计）、最小模型路由接口 |
| T3.6 | 压测与容量 | 并发 SSE 连接、事件聚合后 Kafka 写入吞吐、Kafka 保留窗口磁盘占用、Worker 吞吐、consumer lag 恢复时间，输出默认参数建议 |
| T3.7 | 发布检查清单 | 配置清单、密钥管理、DB 备份恢复、Kafka 多副本/ISR/`acks=all`/Topic 保留/ACL 检查、Docker Compose 本地启动说明、上线前检查项 |

### 8.5 新增配置项总表

| 配置项 | 默认值 | 阶段 | 说明 |
| --- | --- | --- | --- |
| `demo.agent.compaction.trigger-messages` | `30` | P1B | 消息数触发压缩阈值 |
| `demo.agent.compaction.keep-messages` | `10` | P1B | 压缩保留最近消息数 |
| `demo.agent.compaction.truncate-arg-length` | `2000` | P1B | 压缩前工具参数截断长度 |
| `demo.agent.compaction.trigger-tokens` | 空/`0` | P1B | 可选 token 触发阈值 |
| `demo.agent.resilience.model-timeout` | `90s` | P1B | 单次模型调用超时 |
| `demo.agent.resilience.model-max-attempts` | `2` | P1B | 模型调用最大尝试次数 |
| `demo.agent.resilience.tool-timeout` | `45s` | P1B | 单次工具调用超时 |
| `demo.agent.resilience.tool-max-attempts` | `1` | P1B | 工具调用最大尝试次数 |
| `demo.agent.resilience.pending-tool-recovery` | `true` | P1B | 待处理工具恢复 |
| `demo.agent.resilience.iteration-budget-warn-remaining` | `5` | P1B | 剩余轮次提醒阈值，`0` 关闭 |
| `demo.agent.resilience.iteration-budget-reminder` | 通用中文默认文案 | P1B | 轮次预算提醒文本 |
| `demo.observability.trace.enabled` | `true` | P1C | TraceId 过滤器开关 |
| `demo.observability.otel.enabled` | `false` | P1C | OTel 导出开关 |
| `demo.observability.otel.endpoint` | `${OTEL_EXPORTER_OTLP_ENDPOINT:}` | P1C | OTLP HTTP endpoint |
| `demo.observability.otel.headers` | 环境变量注入，不提交 | P1C | 敏感，仅从环境变量/本地忽略文件读取 |
| `demo.auth.enabled` | `false` | P2A | 鉴权开关（生产必须开启） |
| `demo.auth.mode` | `apikey` | P2A | `apikey`（后续可扩展 `jwt`） |
| `demo.auth.api-key` | `${DEMO_AUTH_API_KEY:}` | P2A | 敏感，仅从环境变量注入 |
| `demo.run.role` | `all` | P2B | `all` / `api` / `worker` |
| `demo.run.queue` | `kafka` | P2B | `kafka` / `memory`（memory 仅本地/测试） |
| `demo.run.event-log` | `kafka` | P2B | `kafka` / `memory`（memory 仅本地/测试） |
| `spring.kafka.bootstrap-servers` | `${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}` | P2B | Kafka 地址（标准 Spring 属性） |
| `demo.run.kafka.commands-topic` | `agent.runs.commands` | P2B | 任务命令 Topic |
| `demo.run.kafka.events-topic` | `agent.runs.events` | P2B | 每 run 事件日志 Topic |
| `demo.run.kafka.dlt-topic` | `agent.runs.commands.dlt` | P2B | 命令死信 Topic |
| `demo.run.kafka.topic-partitions` | `6` | P2B | Topic 分区数（新建时生效） |
| `demo.run.kafka.topic-replicas` | `1` | P2B | Topic 副本数；本地 Compose 为 1，生产必须 ≥ 3 |
| `demo.run.kafka.commands-retention` | `7d` | P2B | 命令 Topic 保留时间 |
| `demo.run.kafka.events-retention` | `2h` | P2B | 事件 Topic 保留时间（需大于典型 run 时长） |
| `demo.run.kafka.dlt-retention` | `14d` | P2B | 死信 Topic 保留时间 |
| `demo.run.kafka.consumer-concurrency` | `2` | P2B | 每个 Worker 的消费并发数 |
| `demo.run.kafka.max-poll-records` | `1` | P2B | 单次拉取命令数，控制单 Worker 同时处理量 |
| `demo.run.event-coalesce-window` | `80ms` | P2B | `content`/`thinking` 增量聚合时间窗口 |
| `demo.run.event-coalesce-max-chars` | `512` | P2B | 增量聚合最大字符数，达到即发送 |
| `demo.run.lease-duration` | `60s` | P2B | 租约时长 |
| `demo.run.lease-renew-interval` | `15s` | P2B | 续租间隔 |
| `demo.run.max-attempts` | `3` | P2B | run 最大尝试次数 |
| `demo.run.run-timeout` | `30m` | P2B | 单 run 最大执行时长 |
| `demo.run.reaper-interval` | `15s` | P2B | Reaper 扫描周期 |
| `demo.run.queued-stale-threshold` | `30s` | P2B | `QUEUED` 滞留重发命令阈值 |
| `demo.run.shutdown-grace` | `20s` | P2B | Worker 优雅下线等待窗口 |
| `demo.run.sse-heartbeat` | `15s` | P2C | SSE 心跳间隔 |
| `demo.run.sse-idle-db-check` | `5s` | P2C | 终态兜底检查间隔 |
| `demo.run.max-input-chars` | `8000` | P2C | 单次输入字符上限 |
| `demo.run.max-active-per-user` | `2` | P2C | 单用户活跃 run 上限 |
| `demo.retention.enabled` | `false` | P2C | 保留清理任务开关 |
| `demo.retention.cron` | `0 30 3 * * *` | P2C | 清理任务 cron |
| `demo.retention.message-days` | `90` | P2C | 消息保留天数 |
| `demo.retention.run-days` | `30` | P2C | run 记录保留天数 |
| `demo.retention.batch-size` | `500` | P2C | 单批删除条数 |

> Kafka 连接使用 Spring Boot 标准 `spring.kafka.*`（生产安全认证按部署环境补充，不在仓库写入密钥）；数据库连接继续使用 `spring.datasource.*`，默认 SQLite（`docker` profile 只覆盖 Kafka 地址，不切换数据库）。所有敏感值（Kafka 认证凭据、API Key、OTel headers）只从环境变量或已忽略的 `.env` / `application-local.yml` 注入。Docker Compose 端口、健康检查、卷见 `.env.example` 说明。

### 8.6 测试策略与质量门禁

| 测试层级 | 覆盖内容 | 外部依赖 |
| --- | --- | --- |
| 纯单测 | 状态机、事件映射、`TraceIds`、摘要清洗、中间件（假模型）、DTO 序列化、配置绑定 | 无 |
| SQLite 集成 | Run/Message 存储 CAS、租约、幂等唯一约束、加解密回环、游标分页、DDL 可重复执行、启动表校验 | 临时 SQLite 文件 |
| WebFlux 切片 | `ModelConfigController`、`ChatRunController`、SSE 协议与错误码、`GlobalExceptionHandler`、`AuthWebFilter` | WebTestClient，假 service/store |
| Worker 流程 | 消费命令、事件顺序与聚合、终态落库、偏移提交、重试、fencing、优雅下线、重复命令忽略、DLT | 假 `AgentRuntime` + 内存队列/事件日志 + SQLite |
| Kafka 集成 | 命令生产/消费、手动提交 offset、事件按 offset seek 重放、保留过期检测、DLT、重复投递 | 真实 Kafka ≥ 3.7（Docker Compose 启动），环境变量/profile 开启，默认跳过 |
| Compose 冒烟 | `docker compose up -d --wait` 后 Kafka 健康检查通过，应用 `docker` profile 启动成功、SQLite 表校验通过 | Docker + Compose，按需执行，默认不进入单测 |
| 端到端 | API + Worker + SSE 全链路（`memory` 模式）；可选 Compose 真实 Kafka 模式 | 默认无外部依赖；Kafka 模式按需 |

**质量门禁**

1. `mvn -pl starter test` 全部通过（默认不依赖外部 Kafka、不访问外网）。
2. 原有 43 个测试保持通过；WebFlux 迁移前后接口行为等价。
3. 不引入禁用依赖清单中的组件；`mvn dependency:tree` 无版本冲突。
4. 提交前检查无明文密钥、无 `.env`、无 `application-local.yml`、无本地数据库文件。
5. 每个新增公共类/方法有中文注释；日志使用 `{}` 占位符与 `[tag]` 前缀。
6. 涉及 Kafka/数据库的新增流程必须同时有内存/SQLite 默认测试与可选真实依赖集成测试；文档同步更新 Compose 启动顺序。

### 8.7 依赖变更清单

| 阶段 | 依赖变更 | 用途 | 备注 |
| --- | --- | --- | --- |
| Phase 1A/1B | 无新增运行时依赖 | 契约/韧性/压缩使用现有 AgentScope + Reactor | Reactor 由 AgentScope 传递提供 |
| Phase 1C | 新增 `micrometer-core`；OTel 按需新增 `opentelemetry-api/sdk/exporter-otlp` | 指标与 OTLP 导出 | 版本统一在父 POM/AgentScope 对齐；OTel 默认关闭 |
| Phase 2A | 移除 `spring-boot-starter-web`，新增 `spring-boot-starter-webflux`；测试加 `reactor-test` | WebFlux + SSE；数据库继续 SQLite | 版本由 Spring Boot 3.1.12 BOM 管理 |
| Phase 2B | 新增 `spring-kafka`、`reactor-kafka`（SSE 响应式事件读取，版本对齐后显式管理） | Kafka 任务命令/事件日志 | Kafka 服务端 ≥ 3.7（KRaft）；需验证与 Boot 3.1.12 兼容 |
| Phase 2B | 非 Maven 交付：根 `docker-compose.yml`（仅 Kafka）、`.env.example`、`scripts/dev-up.sh`、`application-docker.yml` | 本地启动 Kafka 并等待健康检查；SQLite 随应用启动 | Compose 文件只放占位与本地默认值，凭据走未提交 `.env` |
| Phase 2C | 可选新增 `spring-boot-starter-actuator` | 健康检查与指标暴露 | 若引入需配置暴露范围与鉴权 |
| 明确不引入 | MyBatis-Plus、Redis 客户端、Temporal、POI/PDFBox、S3 SDK、完整 Spring Security 栈（JWT 需求明确后再评估 OAuth2 Resource Server） | — | 避免过度设计与重复依赖 |

### 8.8 里程碑与交付节奏

| 里程碑 | 对应阶段 | 交付物 | 粗估工作量 | 关键验收 | 可演示内容 |
| --- | --- | --- | --- | --- | --- |
| M0 | Phase 0 | ADR、冻结契约、依赖预检、Compose 可行性确认 | 0.5–1 人日 | 契约无待定项 | 架构文档 |
| M1 | Phase 1A + 1B + 1C | Extension 契约、Runtime、韧性、压缩、可观测 | 4.5–6.5 人日 | 无 WebFlux/Kafka 新依赖；扩展只加 Extension；原测试全绿 | 演示 Runner 接入 `AgentRuntime`，模型耗时日志可见 |
| M2 | Phase 2A | WebFlux、鉴权、全局异常、Run/Message 表与存储 | 2–3 人日 | 旧接口 WebTestClient 回归；新表校验生效 | 模型配置 API 运行于 WebFlux，可选 API Key 保护 |
| M3 | Phase 2B | Run API、Kafka 命令/事件日志、Worker、Reaper、Docker Compose 启动编排 | 3.5–4.5 人日 | 异步执行、重试、取消、优雅下线；Compose 健康检查后再启动服务 | `docker compose up -d --wait` 后 curl 创建 run、查询状态与取消 |
| M4 | Phase 2C | SSE 订阅/重放/心跳/410、历史消息、保留清理、部署文档 | 2–3 人日 | 满足第 9 节 8 条核心验收标准 | 浏览器/curl 端到端续流演示 |
| M5 | Phase 3（按需） | 多实例验证、幂等、HITL、压测、告警、发布检查 | 3–5 人日 | 生产就绪评估通过 | 多实例与压测报告 |

**总体粗估**：M0–M4 约 12.5–18 人日，含 M5 约 15.5–23 人日（不含 HITL、附件等可选能力；粗估随熟悉度与实现细节浮动）。

**推进建议**：

1. 先完成 M0→M1 并合入，确保运行时契约与治理能力稳定；此时不触碰 Web 栈，风险最低。
2. M2 单独评审一次（WebFlux 与技术栈变化），确认后连续推进 M3、M4。
3. M4 完成后做一次完整端到端验收，再根据真实需求决定 M5 中的可选能力，不预先铺开。

### 8.9 实现前需验证的技术不确定项

| 序号 | 不确定项 | 验证时机 | 备选方案 |
| --- | --- | --- | --- |
| 1 | AgentScope 2.0.5 每 run 新建 `HarnessAgent` 的实际开销与行为；取消 API 的准确用法 | Phase 1A 开始前 | 若新建开销大，评估共享实例 + 会话隔离；参考 caigou `DefaultAgentRuntime` 实现 |
| 2 | `HarnessAgent.Builder` 中待处理工具恢复、`ExecutionConfig`、`disableSubagents()` 的实际方法名 | Phase 1B 开始前 | 以 2.0.5 源码/文档为准，不可用则降级为仅配置支持的超时项 |
| 3 | `MiddlewareBase` 能否读取压缩摘要消息、能否在不落库的前提下包装 `ModelCallInput` | Phase 1B 开始前 | 观察中间件降级为只记日志不修改摘要；轮次提醒改为 `onReasoning` 注入临时片段 |
| 4 | 响应式 SSE 事件读取：`reactor-kafka` 手动 assign/seek 与取消订阅释放的可用性 | Phase 2B 开始前 | 验证 `KafkaReceiver` 分配指定分区能力；不可行则用 `KafkaConsumer` 有界 poll 循环跑在 `boundedElastic`，订阅取消时关闭 consumer |
| 5 | OTel SDK/exporter 与 AgentScope 传递依赖的版本兼容 | Phase 1C 开始前 | 以父 POM 统一版本；冲突时隔离为可选模块/独立 profile |
| 6 | WebFlux 下所有阻塞调用点梳理（Controller 中的 JDBC、加解密、文件操作） | Phase 2A 开始前 | 统一 `boundedElastic` 包装；Worker 使用独立调度器，不占用 Netty 事件循环 |
| 7 | SQLite 单写者/并发写限制与 `schema-mysql.sql` 兼容性（唯一约束、索引、删除子查询、`TINYINT` 等） | Phase 2A/2C | SQLite 开启 WAL、忙等待与短事务；所有 CAS 用单条 `UPDATE ... WHERE`；MySQL 脚本仅维护不本地启动 |
| 8 | Docker Compose Kafka（KRaft）健康检查命令与稳定镜像标签 | Phase 2B 开始前 | 选择稳定镜像标签与可用健康检查（`kafka-topics.sh`/`kafka-broker-api-versions.sh`）；`dev-up.sh` 依赖 `up -d --wait` |
| 9 | Kafka produce 与 DB 事务非原子导致的双写窗口 | Phase 2B 开始前 | 采用 Reaper 按 DB 状态重发命令的轻量对账；若实测窗口不可接受，再引入 `agent_run_outbox` 事务表（不预先增加复杂度） |

---

## 9. 影响、风险与验收

| 维度 | 影响 | 风险 | 缓解 |
| --- | --- | --- | --- |
| Web 栈 | MVC -> WebFlux/Netty | Controller/测试/部署变化；阻塞代码可能堵事件循环 | 先 ADR；JDBC 全部 `boundedElastic`；WebTestClient 回归 |
| Kafka | 新增 Kafka 依赖与运维 | 持久化/多副本配置复杂、Topic 保留导致磁盘增长、消费者积压 | 生产多 broker + 副本 ≥3 + ISR/`acks=all` + 幂等生产者；保留时间/大小监控；DB 为事实源，Reaper 按 DB 对账重发 |
| 外部依赖启动 | 新增 Docker Compose（仅 Kafka） | 启动顺序错误、端口冲突、本地环境差异 | `docker-compose.yml` 健康检查 + `scripts/dev-up.sh` 等待 Kafka 健康后再启动；`.env` 本地化且忽略提交；应用启动校验表结构 |
| 数据库 | 新增 run/message 表 | 表结构、索引、加密字段 | 脚本幂等；启动只校验；敏感字段加密 |
| 长任务 | Worker/队列/租约 | 重复执行、工具副作用 | 幂等键、最大重试、人工审批、死信、fencing token |
| SSE | 长连接、代理超时 | 缓冲、断流、游标过期 | 心跳、禁 buffering、410 语义、监控；事件聚合降低写入量 |
| 安全 | 更多公开接口、Kafka 事件含正文 | 越权访问 run/stream、Kafka Topic 未隔离 | 统一鉴权 + 归属校验 + 限流；Kafka ACL/隔离与保留窗口；日志不输出正文 |
| 复杂度 | L3 带来更多组件 | 过度设计 | 同制品 profile、Kafka 作为唯一新增中间件、无 Redis/Temporal、无微服务、按需扩展 |

**核心验收标准：**

1. 业务新增 Tool/中间件/Builder 配置不改主链路。
2. 创建 run 后 API 立即返回，Worker 异步执行。
3. 页面刷新/短断网后通过 `Last-Event-ID` 续流，不重复生成。
4. 客户端断开不默认取消；显式 cancel 能停止 run。
5. Worker 崩溃后任务可被 Reaper 按 DB 租约对账回收并重试；超过次数进入失败。
6. 最终消息落库，Kafka 事件超过保留窗口后仍可查询最终结果；游标过期明确返回 `410`。
7. 全链路有 `traceId/runId`，能定位排队、模型、工具、SSE 各阶段耗时。
8. 无明文密钥/正文进入日志、配置或 Git。
9. 本地通过 Docker Compose 先启动 Kafka 并通过健康检查，SQLite 随应用启动，完成端到端聊天。

---

## 10. 证据文件索引

### 当前脚手架（agent_scope_demo）

- `AGENTS.md`：分层、工具/中间件/持久化/日志/安全约定。
- `README.md`：当前模型配置、加解密、HTTP 接口、目录结构。
- `starter/src/main/java/org/example/scaffold/config/AgentConfiguration.java`：当前单体 Agent 装配。
- `starter/src/main/java/org/example/scaffold/persistence/config/PersistenceConfiguration.java`：状态存储装饰链。
- `starter/src/main/java/org/example/scaffold/state/TrimmingAgentStateStore.java`：保留 versioning 的裁剪实现。
- `starter/src/main/java/org/example/scaffold/common/crypto/SensitiveTextCipher.java`：现有 AES-256-GCM `ENC1:` 实现。
- `starter/src/main/java/org/example/scaffold/controller/model/ModelConfigController.java`：现有模型配置 API。

### caigou-agent（只读参考）

- `README.md`、`AGENTS.md`、`docs/design/HARNESS_REFACTORING_DESIGN.md`、`docs/design/AGENT_EXTENSION_SPEC.md`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/agent/contract/*`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/agent/runtime/{AgentFactory,DefaultAgentRuntime,AgentEventMapper,AgentStateStoreConfiguration,PathSafeAgentStateStore}.java`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/chat/{ChatController,ChatService,SseProtocolAdapter,SseFrameCache}.java`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/auth/{AuthWebFilter,RequestIdentity}.java`、`auth/identity/*`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/observability/{TraceIds,TraceWebFilter,ModelLatencyMiddleware,TracingConfiguration,BaggageSpanProcessor,GlobalErrorHandler}.java`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/capabilities/compaction/*`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/capabilities/resilience/*`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/capabilities/subagent/SubagentAgentBuilderContributor.java`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/capabilities/modelschema/*`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/infrastructure/session/*`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/workspace/WorkspaceSkillBootstrapper.java`
- `caigou-agent-start/src/main/java/com/ke/caigouagent/capabilities/attachments/*`、`sandbox/*`（仅评估，未迁移）
- `caigou-agent-start/src/test/java/com/ke/caigouagent/architecture/AgentBoundaryTest.java`

### 业界参考

- [Microsoft Foundry: Stream long-running agent output with reconnect](https://learn.microsoft.com/en-us/azure/foundry/agents/how-to/stream-with-reconnect)
- [Vercel AI SDK: Chatbot Resume Streams](https://ai-sdk.dev/docs/ai-sdk-ui/chatbot-resume-streams)
- [LangChain: Streaming API / resumable thread streams](https://docs.langchain.com/langsmith/streaming)
- [Spring AI: Streaming Responses](https://docs.spring.io/spring-ai/reference/chatclient/responses.html)
- [Production LLM Streaming Architecture](https://www.anmho.com/articles/production-llm-streaming-architecture)

> 备注：`caigou-agent` 的 `application.yml` 含有敏感配置，本报告未摘录其中任何凭据、密钥、内部地址或连接信息。
