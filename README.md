# agent_score_demo

基于 **AgentScope Java 2.0.5** 与 **Spring Boot 3.1.12** 的基础 Agent 示例，覆盖核心组件与 Harness 能力。
Agent 装配以 AgentScope 2.0.5 官方文档的 Builder API 为主，Spring 仅负责配置绑定与 Bean 生命周期管理。

## 运行

要求：**JDK 17+**（AgentScope Java 2.0.5 最低要求）。

```bash
# 1. 配置模型（Spring Properties，前缀 demo.model；不配置 API Key 也能启动并打印离线组件说明）
#    本地敏感配置（api-key / base-url / 模型名等）放在 starter/src/main/resources/application-local.yml，
#    该文件已加入 .gitignore，不会提交到 Git；可参考同目录 application.yml 中的 demo.model 结构。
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

# 2. 引导式自动演示（默认）
mvn -q -pl starter spring-boot:run

# 3. 交互对话模式（支持 /state /plan /perm /clear /exit）
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments=--chat

# 4. Docker 沙箱模式（需要本机 Docker 可用）
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments=--demo.agent.sandbox-enabled=true
```

`demo.agent.*` 下任意配置都可以用环境变量或命令行参数覆盖，配置定义见
`starter/src/main/resources/application.yml` 与 `AgentProperties`。默认激活 `local` profile，
可通过 `--spring.profiles.active=xxx` 或环境变量 `SPRING_PROFILES_ACTIVE` 切换；本地敏感配置放在
`starter/src/main/resources/application-local.yml`（已忽略，不提交）。

## 目录结构

```text
starter/src/main/java/org/example
├── App.java                          # @SpringBootApplication 启动类
├── config/
│   ├── AgentProperties.java          # @ConfigurationProperties("demo.agent") 配置绑定
│   ├── ModelProperties.java          # @ConfigurationProperties("demo.model") 模型配置（api-key / model-name / base-url / stream）
│   ├── AgentStateProperties.java     # @ConfigurationProperties("demo.agent-state") AgentState 落库裁剪与建表配置
│   ├── AgentConfiguration.java       # Spring 装配中心：Model / Tool / Middleware / Permission / StateStore / HarnessAgent
│   ├── PersistenceConfiguration.java # 数据库持久化装配：DataSource / AgentStateStore / PermissionStateStore
│   └── WorkspaceInitializer.java     # 启动时复制 workspace-template 到 .agentscope/workspace
├── persistence/
│   ├── PermissionStateStore.java             # 权限状态持久化接口（按 userId + sessionId）
│   ├── JdbcPermissionStateStore.java         # JDBC 实现，自动适配 SQLite / MySQL / PostgreSQL / H2
│   ├── PermissionAwareAgentStateStore.java   # AgentStateStore 装饰器：新会话注入默认权限、权限变更自动落库
│   └── TrimmingAgentStateStore.java          # AgentStateStore 装饰器：落库前裁剪上下文，保留摘要与最近消息
├── component/
│   ├── WorkspaceTools.java           # @Tool 注解式工具：时间 / 计算器 / 保存笔记
│   ├── DeleteNoteTool.java           # 继承 ToolBase 的工具：删除笔记 + 内置权限检查
│   ├── AuditLogMiddleware.java       # 覆盖 5 个钩子的审计日志中间件
│   ├── StopOnAllDeniedMiddleware.java# 全部工具被拒绝时立即停止循环
│   ├── PermissionConfig.java         # 权限规则 / 模式构建
│   └── EventPrinter.java             # AgentEvent 流式事件渲染 + HITL 事件收集
├── channel/ChannelDemo.java          # ChatUiChannel / SendOptions 演示
└── runner/AgentDemoRunner.java       # ApplicationRunner：概览 / 引导演示 / 交互对话 / HITL 确认
```

资源目录：

- `starter/src/main/resources/application.yml`：全部外部化配置
- `starter/src/main/resources/workspace-template/`：工作区模板（AGENTS.md、MEMORY.md、knowledge/、skills/、subagents/、tools.json）
- `starter/src/main/resources/skills/`：classpath 技能仓库示例

## 组件与代码映射

| 截图要求 | 实现位置 | 说明 |
| - | - | - |
| 智能体 | `AgentConfiguration#harnessAgent` | `HarnessAgent.builder()` 装配，`destroyMethod = "close"` |
| 消息与事件 | `EventPrinter`、`AgentDemoRunner#printMessageDemo`、`streamWithHitl` | `Msg` / `ContentBlock` 与 `AgentEvent` 流式事件 |
| Middleware | `AuditLogMiddleware`、`StopOnAllDeniedMiddleware` | 5 个钩子：onAgent / onReasoning / onActing / onModelCall / onSystemPrompt |
| Model | `AgentConfiguration#agentModel` | 显式 `DashScopeChatModel.builder()`；无 API Key 时条件装配跳过 |
| Permission System | `PermissionConfig`、`DeleteNoteTool#checkPermissions`、`JdbcPermissionStateStore` | 规则（ALLOW/ASK/DENY）+ 模式 + 工具内置检查 + HITL 确认；权限上下文按会话持久化 |
| Tool | `WorkspaceTools`（注解）、`DeleteNoteTool`（ToolBase） | 注册进 `Toolkit`，注解方式自动注入 `RuntimeContext` |
| 上下文与 AgentState | `RuntimeContext`、`JdbcAgentStateStore` + `TrimmingAgentStateStore` + `PermissionAwareAgentStateStore` | 按 `(userId, sessionId)` 隔离，AgentState 裁剪后持久化到 `agentscope_sessions` |
| Harness 架构 | `AgentConfiguration#harnessAgent` | Harness 在 ReAct 循环上叠加工作区 / 记忆 / 压缩 / 文件系统等能力 |
| 上下文压缩 | `CompactionConfig` + `ToolResultEvictionConfig` | 消息数超阈值摘要压缩；超大工具结果落盘并回填预览 |
| 工作区 Workspace | `WorkspaceInitializer` + `workspace-template/` | AGENTS.md / MEMORY.md / knowledge / skills / subagents / tools.json |
| 记忆 Memory | `MemoryConfig` | 每日日志 `memory/YYYY-MM-DD.md` + 长期记忆 `MEMORY.md` |
| 文件系统 Filesystem | `LocalFilesystemSpec`（默认） | Overlay 语义 + `ROOTED` 路径限制 + 可配置 shell 超时 / 输出上限 |
| 沙箱 Sandbox | `DockerFilesystemSpec`（`sandbox-enabled=true`） | 容器内隔离执行文件操作与 shell，`IsolationScope.USER` |
| 子 Agent Subagent | `workspace-template/subagents/researcher.md`、`SubagentDeclaration` | 工作区声明 + 代码声明的 `reviewer` + 内置 `general-purpose` |
| 技能 Skill | `workspace-template/skills/weekly-report`、`resources/skills/code-explainer` | 工作区自动发现 + `ClasspathSkillRepository` |
| 计划模式 Plan Mode | `enablePlanMode()` / `enterPlanMode()` / `exitPlanMode()` | `plan_enter` / `plan_write` / `plan_exit` 与 `todo_write` |
| Channel | `ChannelDemo` | `agent.channel(ChatUiChannel.create())`、`SendOptions` |

## Spring 管理方式

所有组件均以 Bean 形式管理，便于未来替换或新增扩展模块：

- `Model`：由独立的 `ModelProperties`（`demo.model.*`）驱动，`api-key` / `model-name` / `base-url` / `stream` / `provider` 全部通过 Spring Properties 配置。`AgentConfiguration#agentModel` 当前支持：
  - `provider=dashscope`：`DashScopeChatModel`（阿里云百炼，默认）；
  - `provider=openai`：`OpenAIChatModel`（OpenAI 官方及所有 OpenAI 兼容接口，`base-url` 必填）。
- 工具：`WorkspaceTools`、`DeleteNoteTool` 为 Bean，注入到 `harnessAgent` 方法后注册进同一个 `Toolkit`。
- 中间件：`AuditLogMiddleware`、`StopOnAllDeniedMiddleware` 为 Bean，按需增删。
- 权限：`PermissionContextState` Bean 由 `PermissionConfig` 构建。
- 状态与权限：`AgentStateStore` Bean 链为 `PermissionAwareAgentStateStore -> TrimmingAgentStateStore -> JdbcAgentStateStore`，与 `JdbcPermissionStateStore` 共用同一个 `DataSource`，默认落 SQLite。
- 工作区：`WorkspaceInitializer` Bean 在 `harnessAgent` 之前完成模板初始化。
- Harness 能力开关：`compaction-enabled`、`memory-enabled`、`plan-mode-enabled`、`skills-enabled`、`subagents-enabled`、`sandbox-enabled`。

## 数据库持久化（默认 SQLite，支持多数据库）

AgentState 与会话权限统一落库，默认配置在 `application.yml`：

```yaml
spring:
  datasource:
    url: jdbc:sqlite:.agentscope/agentscope.db
    driver-class-name: org.sqlite.JDBC
```

- 启动时自动创建数据库文件所在目录与两张表（`PersistenceConfiguration#dataSource` 负责目录，Store 构造函数负责建表）。
- SQLite 连接池固定为单连接（`maximumPoolSize=1`），避免多连接并发写触发 `SQLITE_BUSY`。

### 表结构

| 表 | 维护方 | 内容 |
| - | - | - |
| `agentscope_sessions` | 官方 `JdbcAgentStateStore`（`agentscope-extensions-jdbc`） | AgentState 等状态 JSON，按 `(session_id, state_key, item_index)` 存储，带 `version` 列支持 CAS 乐观并发 |
| `agentscope_permission_state` | `JdbcPermissionStateStore` | 按 `(user_key, session_id)` 主键保存权限模式 `mode` 与完整 `PermissionContextState` JSON（规则 + 工作目录），`updated_at` 为更新时间戳 |

### AgentState 落库配置与裁剪

Harness 已在运行期做上下文压缩（`triggerMessages=30`、`keepMessages=10`）；持久化层再增加一道兜底，
避免压缩关闭、压缩失败或上下文异常增长时状态 JSON 无限膨胀：

```yaml
demo:
  agent-state:
    context-keep-messages: 40   # 落库保留的上下文消息条数（含 compaction 摘要）；0 表示关闭裁剪
```

- **何时裁剪**：仅当 `context` 超过 `context-keep-messages` 时生效，`save` 与 `saveIfVersion` 都会裁剪，读操作不裁剪；上限内的状态原样落库，设置 `0` 关闭裁剪。
- **裁剪规则**（`TrimmingAgentStateStore`）：只做消息选择，不修改消息内容——保留最近一条 compaction 摘要消息 + 最近 N 条消息；预算内尽量保留最近一条 user 消息；裁剪后的后缀不从 TOOL 消息开始，避免留下孤立工具结果。thinking 块与摘要消息正文均原样保留。
- **保留的字段**：permissionContext、toolContext、tasksContext、planModeContext、summary、replyId、curIter、shutdownInterrupted 等全部原样保留。本项目启用了计划模式、任务列表和子 Agent，裁剪只替换 context，不能清空这些字段，否则会破坏运行期状态恢复。
- **版本能力**：`TrimmingAgentStateStore` 完整委托 `supportsVersioning` / `getVersioned` / `saveIfVersion`，不因包装丢失 CAS 乐观并发。
- **消息与会话 ID**：JDBC 以字符串保存 sessionId，不需要做路径安全编码；裁剪只选择消息，不改写消息内容，避免影响模型对摘要与 thinking 内容的复用。表结构保持自动创建，适配默认的 SQLite 本地运行。

### 读写流程

1. **新会话**：`getVersioned` 查不到 `agent_state` 时，先查权限表；仍不存在则用 `PermissionContextState` Bean（由 `PermissionConfig` 按 `demo.agent.permission-mode` 构建）作为默认权限，返回 version=0 的初始 AgentState。
2. **权限变更落库**：`/perm` 切换模式、HITL 确认追加 ALLOW 规则后，框架保存 `agent_state`，`PermissionAwareAgentStateStore` 在保存成功（含 CAS 成功）后把 `permissionContext` 同步写入权限表；`saveIfVersion` 冲突失败时不同步。
3. **已有会话**：加载 `agent_state` 后以权限表为准回填权限上下文，避免重启后权限被静态默认模板覆盖；只有 `agent_state` 而无权限表记录的历史数据会补写权限表，权限上下文为空的历史数据会用默认模板补齐。
4. **删除会话**：`delete(userId, sessionId)` 同时删除 `agent_state` 与权限表记录。
5. **不设置 `builder.permissionContext`**：AgentScope 2.0.5 的 `ReActAgent` 首次加载会话时若 builder 提供了初始权限会覆盖数据库中的权限；初始权限改由装饰器仅对新会话注入，保证 `BYPASS` 等运行期变更跨重启生效。

### 切换其他数据库

把 `spring.datasource.*` 换成目标数据库的 URL / 驱动 / 用户名 / 密码，并在 `starter/pom.xml` 引入对应 JDBC 驱动依赖即可：

- AgentState：官方 `AbstractJdbcDialect` 通过 SPI 自动识别 SQLite / MySQL / PostgreSQL / H2，自动建立 `agentscope_sessions`。
- 权限表：`JdbcPermissionStateStore` 按数据库产品名选择列类型与 upsert 语句：
  - SQLite / PostgreSQL：`TEXT` + `ON CONFLICT (user_key, session_id) DO UPDATE`；
  - MySQL / MariaDB：`LONGTEXT` + `ON DUPLICATE KEY UPDATE`；
  - H2：`CLOB` + `MERGE INTO ... KEY (user_key, session_id)`；
  - 其他数据库：`TEXT` + 通用 `UPDATE` 未命中再 `INSERT`（事务包裹）。

### 测试

```bash
mvn -pl starter test
```

- `SqlitePersistenceTest`：官方方言自动识别、AgentState CRUD + CAS 版本、权限表 CRUD、重启恢复与默认权限隔离。
- `TrimmingAgentStateStoreTest`：超限裁剪、上限内原样落库、摘要保留、最近 user 保留、TOOL 后缀清理、关闭裁剪、版本委托与 CAS 透传。
- `HarnessAgentPersistenceIntegrationTest`：真实 `HarnessAgent` 切换权限模式、修改 AgentState 后重建 Agent 从 SQLite 恢复。
- `PersistenceConfigurationTest`：Spring 装配（SQLite 数据源、目录/建表、Store Bean 读写与 CAS、`demo.agent-state.*` 配置驱动裁剪）。

## 说明

- 当 Spring 属性 `demo.model.api-key` 为空（默认占位读取 `DASHSCOPE_API_KEY`）时，`agentModel` 与 `harnessAgent` Bean 不创建，应用仍会启动、
  初始化工作区并打印离线组件地图，方便阅读代码结构。
- 工作区、状态与记忆默认生成在启动目录下的 `.agentscope/`（已加入 `.gitignore`）。
- API 使用严格对齐 AgentScope Java 2.0.5（官方文档：<https://java.agentscope.io/v2.0.5/zh/docs/quickstart>）。
