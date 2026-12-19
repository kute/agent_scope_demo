# agent_scope_demo

基于 **AgentScope Java 2.0.5** 与 **Spring Boot 3.1.12** 的基础 Agent 脚手架，覆盖核心组件与 Harness 能力。
Agent 装配以 AgentScope 2.0.5 官方文档的 Builder API 为主，Spring 负责配置绑定与 Bean 生命周期管理。

项目按职责分为两层，**脚手架能力与演示初始化内容不混放**：

- `org.example.scaffold.*`：脚手架层。Agent 装配（配置绑定、模型、工具、中间件、权限、状态存储、`HarnessAgent`）、数据库持久化、AgentState 裁剪、工作区准备钩子都在这里；其中的工具、中间件是脚手架自带的示例实现，按业务替换即可，不属于演示初始化。
- `org.example.demo.*`：演示初始化与演示运行内容。只放“为了让示例跑起来而准备的初始化数据/流程”和演示驱动：示例工作区模板复制（`DemoWorkspaceInitializer`）、示例默认权限模板（`DemoPermissionConfiguration` / `DemoPermissionPolicy`）、演示运行器（`AgentDemoRunner`）、Channel 演示（`ChannelDemo`）。生产环境中这些工作区、权限配置应提前准备完备（或由部署流程/配置中心下发），可直接删除本包。

## 运行

要求：**JDK 17+**（AgentScope Java 2.0.5 最低要求）。

### 0. 数据库初始化（首次启动前必须执行）

应用启动时**不会自动建表**，只校验表是否存在；表不存在会快速失败并提示执行初始化脚本。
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

初始化脚本会创建 `agentscope_sessions`、`agentscope_permission_state`、`agentscope_model_config` 三张表。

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

服务启动后默认监听 `8080`（可通过 `SERVER_PORT` 或 `server.port` 覆盖），提供模型配置管理接口：

| 方法 | 路径 | 说明 |
| - | - | - |
| `GET` | `/api/model/config` | 查询当前生效配置（API Key 仅返回脱敏摘要） |
| `PUT` | `/api/model/config` | 保存 / 更新数据库默认配置并立即热切换 |
| `DELETE` | `/api/model/config` | 删除数据库配置并回退到 `demo.model.*` |
| `POST` | `/api/model/config/refresh` | 重新读取数据库并原子刷新模型 |

```bash
# 查询当前配置
curl http://localhost:8080/api/model/config

# 更新配置：apiKey 明文仅出现在请求中，服务端加密为 ENC1: 密文后入库
curl -X PUT http://localhost:8080/api/model/config \
  -H 'Content-Type: application/json' \
  -d '{"provider":"openai","modelName":"gpt-4.1-mini","baseUrl":"https://api.openai.com/v1",
       "apiKey":"sk-xxxxxx","stream":true,"enabled":true,"updatedBy":"admin"}'

# 外部直接改库后刷新
curl -X POST http://localhost:8080/api/model/config/refresh

# 清除数据库配置并回退 demo.model.*
curl -X DELETE http://localhost:8080/api/model/config
```

- API Key 留空且不传 `clearApiKey` 时保留已有密文；传 `"clearApiKey": true` 时清除密文并改为继承 `demo.model.api-key`。
- 参数非法返回 `400`，服务端状态异常（如未配置加密密钥、持久化失败）返回 `500`，错误体格式为 `{"error":"..."}`。
- 该接口默认未接入鉴权，仅用于内部管理 / 本地测试；生产环境需在网关或安全层增加认证授权。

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
# 引导式自动演示（默认）
mvn -q -pl starter spring-boot:run

# 交互对话模式（支持 /state /plan /perm /clear /exit）
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments=--chat

# Docker 沙箱模式（需要本机 Docker 可用）
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments=--demo.agent.sandbox-enabled=true
```

`demo.agent.*` 下任意配置都可以用环境变量或命令行参数覆盖，配置定义见
`starter/src/main/resources/application.yml` 与 `AgentProperties`。默认激活 `local` profile，
可通过 `--spring.profiles.active=xxx` 或环境变量 `SPRING_PROFILES_ACTIVE` 切换；本地敏感配置放在
`starter/src/main/resources/application-local.yml`（已忽略，不提交）。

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

资源目录：

- `starter/src/main/resources/application.yml`：全部外部化配置
- `starter/src/main/resources/db/`：数据库初始化脚本（`schema-*.sql`）
- `starter/src/main/resources/workspace-template/`：工作区模板（AGENTS.md、MEMORY.md、knowledge/、skills/、subagents/、tools.json）
- `starter/src/main/resources/skills/`：classpath 技能仓库示例

## 组件与代码映射

| 截图要求 | 实现位置 | 说明 |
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

**建表语句不在 Java 代码中拼接**，统一维护在 `starter/src/main/resources/db/schema-*.sql`，由部署方在首次启动前执行（见上文「0. 数据库初始化」）。应用只负责校验表是否存在，缺失时快速失败。

| 表 | 维护方 | 内容 |
| - | - | - |
| `agentscope_sessions` | 官方 `JdbcAgentStateStore`（`agentscope-extensions-jdbc`） | AgentState 等状态 JSON，按 `(session_id, state_key, item_index)` 存储，带 `version` 列支持 CAS 乐观并发 |
| `agentscope_permission_state` | `JdbcPermissionStateStore` | 按 `(user_id, session_id)` 主键保存权限模式 `mode` 与完整 `PermissionContextState` JSON（规则 + 工作目录），`updated_at` 为更新时间戳（epoch 毫秒） |
| `agentscope_model_config` | `JdbcModelConfigStore` | 单条默认模型配置（固定 `id=1`）；空字段继承 `demo.model.*`，`api_key_encrypted` 仅存 `ENC1:` 前缀 AES-256-GCM 密文，`updated_at` 为更新时间戳（epoch 毫秒） |

`agentscope_sessions` 的表结构必须与所用版本的 `agentscope-extensions-jdbc` 方言保持一致（SQL 文件头部有说明），升级扩展版本时需同步核对。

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
- **DML**：集中定义在 `PermissionSql` / `ModelConfigSql` 常量中（完整 SQL，不使用方法内字符串拼接），统一使用 `?` 占位符并由 `PreparedStatement` 绑定参数。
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

## 说明

- 当数据库 `agentscope_model_config` 无启用配置且 Spring 属性 `demo.model.api-key` 为空（默认占位读取 `DASHSCOPE_API_KEY`）时，
  `ModelConfigService` 标记模型未激活，`ReloadableModel` 仍作为 `Model` Bean 注入 `HarnessAgent`；应用仍会启动、初始化工作区并打印离线组件地图，方便阅读代码结构。
  此时真正调用模型会抛出带配置指引的异常；补全配置并调用 `ModelConfigService#refresh()` 后即可原子切换为可用模型。
- 工作区、状态与记忆默认生成在启动目录下的 `.agentscope/`（已加入 `.gitignore`）。
- 演示工作区模板（`resources/workspace-template/`）与示例工作区初始化（`DemoWorkspaceInitializer`）属于演示内容；生产环境应提前准备工作区文件，或删除 `org.example.demo` 包。
- API 使用严格对齐 AgentScope Java 2.0.5（官方文档：<https://java.agentscope.io/v2.0.5/zh/docs/quickstart>）。
