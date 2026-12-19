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

#### 从旧版本升级（`user_key` → `user_id`）

旧版本脚手架创建的权限表列名为 `user_key`，当前代码使用 `user_id`。`CREATE TABLE IF NOT EXISTS`
不会修改已存在的表，因此旧库启动时会报 `no such column: user_id`，并提示执行迁移脚本。
保留数据时执行对应迁移脚本（仅需一次，执行前先备份）：

```bash
# SQLite
cp .agentscope/agentscope.db .agentscope/agentscope.db.bak
sqlite3 .agentscope/agentscope.db \
  < starter/src/main/resources/db/migration-sqlite-user-key-to-user-id.sql

# MySQL / MariaDB
# mysql -h 127.0.0.1 -u root -p agent_demo \
#   < starter/src/main/resources/db/migration-mysql-user-key-to-user-id.sql
```

本地数据无需保留时，也可以直接删除数据库文件后重新执行 `db/schema-sqlite.sql`。

### 1. 配置模型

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
│   ├── config/
│   │   ├── AgentProperties.java                  # @ConfigurationProperties("demo.agent")
│   │   ├── ModelProperties.java                  # @ConfigurationProperties("demo.model")
│   │   └── AgentConfiguration.java               # Model / Tool / Middleware / HarnessAgent 装配
│   ├── component/
│   │   ├── tools/WorkspaceTools.java             # 示例工具（注解式）：时间 / 计算器 / 保存笔记
│   │   ├── tools/DeleteNoteTool.java             # 示例工具（ToolBase）：删除笔记 + 内置权限检查
│   │   ├── AuditLogMiddleware.java               # 审计日志中间件（5 个钩子）
│   │   ├── StopOnAllDeniedMiddleware.java        # 全部工具被拒绝时停止循环
│   │   └── EventPrinter.java                     # AgentEvent 流式事件渲染 + HITL 事件收集
│   ├── persistence/
│   │   ├── PersistenceConfiguration.java         # DataSource / AgentStateStore / PermissionStateStore 装配
│   │   ├── PermissionSql.java                    # 权限表 SQL 集中定义（全部使用 ? 占位符）
│   │   ├── PermissionStateStore.java             # 权限状态持久化接口（按 userId + sessionId）
│   │   ├── JdbcPermissionStateStore.java         # 权限表 JDBC 实现（启动校验表存在，不建表）
│   │   └── PermissionAwareAgentStateStore.java   # AgentStateStore 装饰器：新会话注入默认权限、权限变更落库
│   ├── state/
│   │   ├── AgentStateProperties.java             # @ConfigurationProperties("agentscope.state")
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
- `starter/src/main/resources/db/`：数据库初始化脚本（`schema-*.sql`）与旧版结构迁移脚本（`migration-*.sql`）
- `starter/src/main/resources/workspace-template/`：工作区模板（AGENTS.md、MEMORY.md、knowledge/、skills/、subagents/、tools.json）
- `starter/src/main/resources/skills/`：classpath 技能仓库示例

## 组件与代码映射

| 截图要求 | 实现位置 | 说明 |
| - | - | - |
| 智能体 | `AgentConfiguration#harnessAgent` | `HarnessAgent.builder()` 装配，`destroyMethod = "close"` |
| 消息与事件 | `EventPrinter`、`AgentDemoRunner#printMessageDemo`、`streamWithHitl` | `Msg` / `ContentBlock` 与 `AgentEvent` 流式事件 |
| Middleware | `AuditLogMiddleware`、`StopOnAllDeniedMiddleware` | 5 个钩子：onAgent / onReasoning / onActing / onModelCall / onSystemPrompt |
| Model | `AgentConfiguration#agentModel` | 显式 `DashScopeChatModel` / `OpenAIChatModel` Builder；无 API Key 时条件装配跳过 |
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

- `Model`：由独立的 `ModelProperties`（`demo.model.*`）驱动，`api-key` / `model-name` / `base-url` / `stream` / `provider` 全部通过 Spring Properties 配置。`AgentConfiguration#agentModel` 当前支持：
  - `provider=dashscope`：`DashScopeChatModel`（阿里云百炼，默认）；
  - `provider=openai`：`OpenAIChatModel`（OpenAI 官方及所有 OpenAI 兼容接口，`base-url` 必填）。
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
- **DML**：集中定义在 `PermissionSql` 常量中（完整 SQL，不使用方法内字符串拼接），统一使用 `?` 占位符并由 `PreparedStatement` 绑定参数。
- **官方存储**：`agentscope_sessions` 的 DML 由 `agentscope-extensions-jdbc` 的方言实现管理（内部同样全部使用预编译参数），本项目不重复实现。
- **跨库写入**：权限表写入采用“事务内先 `UPDATE`，未命中再 `INSERT`”的通用写法，不依赖各数据库私有的 upsert 语法。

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

### 测试

```bash
mvn -pl starter test
```

测试库会先执行 `db/schema-sqlite.sql` 初始化，模拟部署方建表步骤（应用不自动建表）：

- `SqlitePersistenceTest`：官方方言自动识别、AgentState CRUD + CAS 版本、权限表 CRUD、重启恢复与默认权限隔离。
- `TrimmingAgentStateStoreTest`：超限裁剪、上限内原样落库、摘要保留、最近 user 保留、TOOL 后缀清理、关闭裁剪、版本委托与 CAS 透传。
- `HarnessAgentPersistenceIntegrationTest`：真实 `HarnessAgent` 切换权限模式、修改 AgentState 后重建 Agent 从 SQLite 恢复。
- `PersistenceConfigurationTest`：Spring 装配（SQLite 数据源、初始化脚本建表、Store Bean 读写与 CAS、`agentscope.state.*` 配置驱动裁剪、缺表快速失败提示）。

## 说明

- 当 Spring 属性 `demo.model.api-key` 为空（默认占位读取 `DASHSCOPE_API_KEY`）时，`agentModel` 与 `harnessAgent` Bean 不创建，应用仍会启动、
  初始化工作区并打印离线组件地图，方便阅读代码结构。
- 工作区、状态与记忆默认生成在启动目录下的 `.agentscope/`（已加入 `.gitignore`）。
- 演示工作区模板（`resources/workspace-template/`）与示例工作区初始化（`DemoWorkspaceInitializer`）属于演示内容；生产环境应提前准备工作区文件，或删除 `org.example.demo` 包。
- API 使用严格对齐 AgentScope Java 2.0.5（官方文档：<https://java.agentscope.io/v2.0.5/zh/docs/quickstart>）。
