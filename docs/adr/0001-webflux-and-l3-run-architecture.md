# ADR 0001：WebFlux + L3-lite 长任务运行架构

- 状态：已接受（Phase 0）
- 日期：2026-12-20
- 决策范围：Web 栈、Run 状态机、Kafka 任务队列与事件日志、Worker/Reaper、SQLite 持久化、本地外部依赖启动方式
- 关联文档：`caigou-agent-scaffold-comparison-report.md` 第 3、5、8 章

## 1. 背景

当前脚手架 `agent_scope_demo` 基于 Spring MVC + AgentScope Java 2.0.5，只提供同步的 `/api/model/config` 接口和命令行演示。目标是把脚手架升级为企业级生产形态：

- HTTP 聊天采用 SSE，支持断线续流、取消与历史回放；
- 长任务与 HTTP 连接解耦，API 重启、Worker 崩溃后可恢复；
- 扩展点稳定，新增业务工具/中间件/Builder 配置不需要改主装配类；
- 本地开发成本可控，不引入 Redis、Temporal、微服务拆分等额外复杂度。

## 2. 决策

### 2.1 总体形态：L3-lite

采用 **API/Worker 逻辑分离 + 持久化 Run 状态 + Kafka 任务命令/事件日志 + AgentState checkpoint + WebFlux SSE + 最终消息落库**。

- API 与 Worker 使用同一构建产物，通过 `demo.run.role=api|worker|all`（或 Spring profile）启动不同角色。
- 数据库是事实源：run 状态、租约、取消标记、幂等键、最终消息、AgentState 都在数据库。
- Kafka 是持久化传输与事件日志：`agent.runs.commands` 承载任务命令，`agent.runs.events` 承载每 run 事件流。
- AgentScope 是唯一 Agent 执行内核，Worker 通过 `AgentRuntime` 门面调用 `HarnessAgent`，不复制 SDK 执行逻辑。

明确不做：Temporal 级工作流引擎、逐 token 落库、完整事件溯源、API/Worker 拆仓、多智能体平台。

### 2.2 Web 栈：Spring WebFlux

- AgentScope 输出是 Reactor `Flux`，WebFlux 可直接映射为 `Flux<ServerSentEvent<RunEvent>>`。
- 取消、背压、长连接管理比 MVC `SseEmitter` 更自然，避免未来二次迁移。
- 迁移时移除 `spring-boot-starter-web`，避免 Boot 继续选择 Servlet 栈。
- JDBC、加解密、文件 IO 等阻塞调用统一 `subscribeOn(Schedulers.boundedElastic())`，禁止阻塞 Netty 事件循环。
- `/api/model/config` 路径与语义保持不变，测试从 MockMvc 迁移到 WebTestClient。

### 2.3 Run 状态机

```text
QUEUED -> RUNNING -> COMPLETED
                  -> FAILED
                  -> CANCELLED
                  -> WAITING_APPROVAL（Phase 3 可选）-> RUNNING
```

- `QUEUED` 取消：直接 CAS 到 `CANCELLED`，不执行。
- `RUNNING` 取消：写 `cancel_requested=1`，Worker 每 ≤ 1s 轮询并中断本地执行。
- 租约过期：`attempt < max_attempts` 时由 Reaper 重新入队；否则 `FAILED / LEASE_EXPIRED_MAX_ATTEMPTS`。
- 所有状态更新使用单条 CAS：`UPDATE agent_run SET ... WHERE run_id=? AND status=? [AND lease_owner=? AND attempt=?]`；受影响行数为 0 即竞争失败，Worker 必须中止本地执行。
- `attempt` 同时作为 fencing token，拒绝僵尸 Worker 的迟到写回。
- 单会话单活跃 run 由唯一约束 `(session_id, active_key)` 保证（活跃态 `active_key='ACTIVE'`，终态 `NULL`）。

### 2.4 Kafka 主题与事件坐标

```text
agent.runs.commands          key = sessionId，consumer group = agent-workers，手动提交 offset
agent.runs.events            key = runId，按时间（默认 2h）与大小保留
agent.runs.commands.dlt      key = sessionId，反序列化失败/非法命令，保留 14d
```

- 事件 Topic 按 `runId` 分区：同一 run 固定落到同一分区，分区内 offset 单调递增，天然保证单 run 事件有序。
- SSE `id` 直接使用 `{partition}:{offset}`，即 `Last-Event-ID` 游标，不额外维护 `seq`。
- 生产端：`acks=all`、`enable.idempotence=true`、重试上限、`compression.type=lz4|zstd`。
- 消费端：`enable.auto.commit=false`、手动提交、`max.poll.records=1`（可配）。
- 生产环境要求集群 ≥ 3 broker、副本数 ≥ 3、`min.insync.replicas=2`，关闭 broker 自动建 Topic；本地 Compose 单 broker、副本数 1，仅用于开发。
- 事件保留到期后旧游标返回 `410 Gone`，最终状态与消息仍可从数据库查询。

### 2.5 DB 与 Kafka 双写对账

DB 提交与 Kafka produce 不是原子操作，采用轻量对账：

- 创建 run 后 produce 失败：CAS 标记 `FAILED / ENQUEUE_FAILED` 并返回 `503`，避免 `QUEUED` 悬挂。
- produce 前进程崩溃：Reaper 扫描滞留 `QUEUED` 超过阈值（默认 30s）的 run，重新 produce 命令。
- Worker 崩溃/失联：Reaper 扫描 `RUNNING` 且 `lease_until` 过期的 run，按 `attempt` 与 `max_attempts` 决定重试或失败。
- 重复命令：消费端以数据库 CAS 幂等，处理成功后提交 offset。
- 不预先引入 outbox 表；若实测双写窗口不可接受，再增加 `agent_run_outbox`。

### 2.6 数据库：SQLite 为默认，MySQL 脚本仅兼容保留

- 本地与默认运行使用 SQLite（`jdbc:sqlite:.agentscope/agentscope.db`），不启动 MySQL 容器。
- SQLite 连接池保持单连接，开启 WAL、忙等待与短事务；所有状态变更使用单条 `UPDATE ... WHERE`，避免长事务与读改写竞争。
- `db/schema-sqlite.sql` 是运行时主脚本；`db/schema-mysql.sql` 同步维护，作为未来切换 MySQL 的兼容脚本，不在本地验证 MySQL 服务。
- 应用启动仍只校验表、不自动建表；缺表快速失败并提示初始化脚本。
- 多实例验证如共享 SQLite 文件仅限同机实验；生产多实例建议切换 MySQL/PostgreSQL。

### 2.7 本地外部依赖：Docker Compose 只启动 Kafka

- 根目录 `docker-compose.yml` 只包含一个 `kafka` 服务（KRaft 单节点、命名卷、健康检查）。
- `scripts/dev-up.sh` 执行 `docker compose up -d --wait`，等待 Kafka 健康后再启动应用（`docker` profile）。
- `application-docker.yml` 只覆盖 `spring.kafka.bootstrap-servers` 与 `demo.run.role=all`，不切换数据源。
- `.env` 加入 `.gitignore`，`.env.example` 只放占位与本地默认值；Kafka SASL/ACL 凭据只从环境变量注入。

### 2.8 契约冻结

#### HTTP API

| 方法与路径 | 成功响应 | 主要错误 |
| --- | --- | --- |
| `POST /api/chat/runs` | `202` 新建 / `200` 幂等命中：`{runId, sessionId, status, streamUrl, createdAt}` | `400/401/409/503` |
| `GET /api/chat/runs/{runId}` | `200` run 状态、错误码、usage、消息引用 | `404` |
| `GET /api/chat/runs/{runId}/stream` | `200 text/event-stream` | `400/401/404/410` |
| `POST /api/chat/runs/{runId}/cancel` | `202` 已受理 / `200` 已终态 | `404` |
| `GET /api/chat/sessions/{sessionId}/messages?before=&limit=` | `200 {items, nextBefore}` | `403/404` |

#### SSE 事件

| event | data |
| --- | --- |
| `run_started` | `{runId, sessionId, traceId}` |
| `thinking` | `{delta}` |
| `content` | `{delta}` |
| `tool_start` | `{toolCallId, name}` |
| `tool_end` | `{toolCallId, name, state, durationMs}` |
| `run_completed` | `{status, usage, outputMessageId}` |
| `run_failed` | `{code, message}` |
| `run_cancelled` | `{reason}` |

心跳使用 SSE 注释行 `: heartbeat`（无 `id`，不写 Kafka）；`Last-Event-ID` 优先请求头，兼容 `?lastEventId=`；游标过期返回 `410`；客户端断开只结束订阅，不取消 run。

#### 统一错误体

```json
{ "code": "RUN_ALREADY_ACTIVE", "message": "当前会话已有运行中的任务", "traceId": "8f2c..." }
```

业务码冻结：`RUN_NOT_FOUND`、`RUN_ALREADY_ACTIVE`、`IDEMPOTENCY_CONFLICT`、`INVALID_EVENT_CURSOR`、`EVENT_CURSOR_EXPIRED`、`AUTH_REQUIRED`、`AUTH_FORBIDDEN`、`RUNTIME_UNAVAILABLE`、`INVALID_ARGUMENT`、`INTERNAL_ERROR`。

#### 扩展契约

- `ToolExtension#register(Toolkit)`
- `MiddlewareExtension#middleware()`，返回 `MiddlewareBase`
- `AgentBuilderExtension#extend(HarnessAgent.Builder)`
- `AgentRuntime#stream(AgentCommand)` / `#cancel(runId)`
- `AgentCommand(runId, sessionId, userId, input, traceId)`
- sealed `AgentRuntimeEvent`：`Start`、`Thinking`、`ThinkingEnd`、`Content`、`ToolStart`、`ToolEnd`、`End`、`Error`

## 3. 依赖与 API 预检结论

### 3.1 已确认可用（本机缓存）

| 项 | 结论 |
| --- | --- |
| JDK | 17 可用：`/Library/Java/JavaVirtualMachines/jdk-17.0.3.1.jdk/Contents/Home`（`java -version` 默认仍是 1.8，构建需显式设置 `JAVA_HOME`） |
| Reactor | `reactor-core 3.5.17`（由 AgentScope 传递），与 WebFlux 3.1.12 匹配 |
| WebFlux | `spring-boot-starter-webflux:3.1.12` 已在本机仓库 |
| reactor-test | `3.5.17` 已在本机仓库 |
| SQLite | `sqlite-jdbc` 已就绪，现有 43 个测试通过 |

### 3.2 AgentScope 2.0.5 API 核对

通过 `javap` 核对 jar 内实际签名：

- `HarnessAgent` 提供 `interrupt()` / `interrupt(RuntimeContext)`，`AgentRun` 提供 `cancel()`，可用于 `AgentRuntime#cancel(runId)`。
- `HarnessAgent.Builder` 提供 `enablePendingToolRecovery(boolean)`、`modelExecutionConfig(ExecutionConfig)`、`toolExecutionConfig(ExecutionConfig)`、`maxRetries(int)`、`disableSubagents()`、`compaction(CompactionConfig)`、`middlewares(List<? extends MiddlewareBase>)`。
- `ExecutionConfig.Builder` 提供 `timeout`、`maxAttempts`、`initialBackoff`、`maxBackoff`、`backoffMultiplier`、`retryOn`。
- `MiddlewareBase` 五个钩子与现有实现一致；`RuntimeContext` 支持按 key/class 存取，可用于 traceId/runId 透传。
- `CompactionConfig.Builder` 提供 `triggerMessages`、`keepMessages`、`truncateArgs`、`flushBeforeCompact`、`offloadBeforeCompact`、`summaryPrompt`。

结论：Phase 1A/1B 的契约、取消、韧性、压缩配置均可在 2.0.5 现有 API 上实现，无需升级 SDK。

### 3.3 当前环境阻塞项

| 项 | 现状 | 影响与处理 |
| --- | --- | --- |
| Docker | 本机 `docker` / `docker compose` 命令不存在 | 无法执行 Compose 冒烟与真实 Kafka 集成测试；`docker-compose.yml`、`dev-up.sh` 仍按契约交付，冒烟测试标记为按需/跳过，待环境具备后补跑 |
| Maven 镜像 | `maven.lianjia.com` 连接超时，`dependency:get` 失败 | 无法下载 `spring-kafka:3.0.13`、`reactor-kafka:1.3.23`；本机 `spring-kafka` 仅有 2.8.x（与 Boot 3 不兼容），`kafka-clients` 有 3.4.0/3.9.1 |
| Kafka 依赖策略 | 采用接口隔离 | Phase 2B 前先完成 `RunQueue`/`RunEventLog` 接口与内存实现；Kafka 适配层在依赖可解析后接入。若镜像长期不可用，退化为直接使用本机已有的 `kafka-clients:3.4.0` 手写生产者/有界 poll 消费者，功能语义不变 |

> 上述阻塞不改变架构决策，只影响 Phase 2B 的验证方式与依赖接入顺序。

## 4. 后果

正向：

- HTTP 连接与生成解耦，API 可重启、可水平扩容，Worker 可独立扩容。
- 事件日志支持按 offset 重放，断线续流语义明确。
- 数据库承担活跃 run、租约、取消、幂等，Kafka 承担持久化队列与事件流，不引入 Redis。
- 本地只需 Docker 启动 Kafka，SQLite 零运维。

代价与约束：

- 需要维护 DB 与 Kafka 双写对账（Reaper），并保证消费端 CAS 幂等。
- SQLite 单写者限制要求短事务与单条 CAS；多实例生产需切换关系型数据库。
- Kafka 事件 Topic 含用户增量正文，必须做 ACL/隔离与保留窗口控制，日志不得打印正文。
- 有副作用的工具必须使用 `runId + toolCallId` 幂等键，或进入人工审批。

## 5. 实施顺序

1. Phase 0：本 ADR、契约冻结、依赖/API 预检、43 个测试基线。
2. Phase 1A：`runtime.contract`、`AgentFactory`、`DefaultAgentRuntime`、`AgentEventMapper`，收敛 `AgentConfiguration`。
3. Phase 1B/1C：韧性、压缩治理、TraceId/模型耗时/指标。
4. Phase 2A：WebFlux 迁移、鉴权、全局异常、Run/Message 表与存储。
5. Phase 2B：Run API、Kafka 队列/事件日志、Worker、Reaper、Compose 编排。
6. Phase 2C：SSE 重放/心跳/410、取消闭环、历史消息、保留清理、部署文档。
