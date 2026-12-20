# AGENTS.md

本文件为在本仓库工作的 AI 编码代理提供约定。代码注释、日志文案与文档统一使用中文。

## 代码搜索：统一使用 CodeGraph

**代码搜索使用 CodeGraph**（索引目录 `.codegraph/`，已加入 `.gitignore`）。查找符号、调用关系、任务上下文、改动影响面时优先使用 CodeGraph，不要一开始就用 grep / 全文搜索。

```bash
codegraph status                  # 查看索引状态与统计
codegraph query "<符号名>"        # 按符号名搜索（可选 -l 数量 / -k 类型）
codegraph context "<任务描述>"     # 生成与任务相关的上下文（Markdown）
codegraph callers "<符号名>"      # 查询调用方
codegraph callees "<符号名>"      # 查询被调用方
codegraph impact "<符号名>"       # 评估改动影响面
codegraph files                   # 查看已索引的文件结构
codegraph sync                    # 增量同步；外部改动较多时可执行 codegraph index --force
```

- 客户端已配置 CodeGraph MCP 时，直接使用对应的 MCP 工具完成等价查询。
- 仅在搜索字面量、配置、SQL、Markdown 等非代码内容，或 CodeGraph 未覆盖时，再使用 grep / read。

## 项目概览

- 技术栈：Spring Boot 3.1.12 + AgentScope Java 2.0.5，要求 JDK 17+。
- Agent 装配以 AgentScope 2.0.5 官方 Builder API 为主；Spring 负责配置绑定、Bean 生命周期与装配。
- 分层约定：
  - `org.example.scaffold.*`：脚手架层（Agent 装配、模型配置加载与热刷新、持久化、状态裁剪、工作区准备钩子，以及示例工具/中间件）；其中 `scaffold.common.*` 放通用工具（如加解密），不依赖业务模型；
  - `org.example.demo.*`：仅放演示初始化与演示运行内容（示例工作区、默认权限模板、演示运行器、Channel 演示）。不要把演示初始化逻辑放进 `scaffold`。

## 常用命令

```bash
# 运行测试
mvn -pl starter test

# 首次启动前初始化默认 SQLite 数据库（应用不会自动建表）
mkdir -p .agentscope
sqlite3 .agentscope/agentscope.db < starter/src/main/resources/db/schema-sqlite.sql

# 启动服务（默认不执行任何演示）；演示需显式开启 demo.runner.enabled
mvn -q -pl starter spring-boot:run
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments="--demo.runner.enabled=true --chat"

# 多 JDK 环境：Maven 自身必须跑在 JDK 17+ 上，脚本内已固定切到 JDK 17
scripts/dev-up.sh
```

Maven 自身必须运行在 **JDK 17+**（不只是编译目标）：终端 `JAVA_HOME` 若指向 JDK 8，加载
`spring-boot-maven-plugin:3.1.12` 会直接抛 `UnsupportedClassVersionError`（class file version 61.0，
运行时只识别到 52.0）。多 JDK 机器上用 `scripts/dev-up.sh`（内部 `export JAVA_HOME=$(/usr/libexec/java_home -v 17)`），
或手动加前缀 `JAVA_HOME=$(/usr/libexec/java_home -v 17)`。

## 编码约定

### 代码风格

- 新增代码保持简洁高效：优先复用 JDK / Spring 既有能力（如 `JdbcTemplate`、`TransactionTemplate`），避免重复解析、重复构建和无用分支。
- 通用工具放 `org.example.scaffold.common.*`，不依赖业务模型包；公开类、公开方法必须有清晰中文注释，复杂流程补充必要行内注释。
- HTTP Controller 统一放在 `org.example.scaffold.controller.*`，按业务域建立子包（如 `controller.model`）；Controller 包只放控制器，纯 HTTP 请求 / 响应 DTO 放在 `controller.<domain>.dto`，业务逻辑仍留在对应领域包。
- `org.example.scaffold.model` 按职责拆分为 `config`（配置对象与装配）、`service`（配置服务与跨层服务入参）、`persistence`（表读写、SQL 与持久化行对象）、`provider`（厂商策略与本地客户端缓存）、`runtime`（可重载模型），不在领域根包平铺实现类。
- 新增类先确认职责与所属层再确定包名；`record` 也按用途归层，不与 Controller、Service 等平铺混放。
- `ModelStrategy` 实现通过 `@Component` 自动扫描注册；`ModelConfiguration` 只注入 `List<ModelStrategy>`，不得逐个声明具体厂商 Bean，也不得在 `ModelProvider` 内硬编码默认厂商清单。

### 日志

- 统一使用 Lombok `@Slf4j`（`lombok.extern.slf4j.Slf4j`）的 `log` 输出日志，禁止使用 `System.out` / `System.err` / `printStackTrace`。
- 日志使用 `{}` 占位符，保持 `[tag]` 前缀与文案风格一致（如 `[事件]`、`[audit]`、`[workspace]`、`[state]`、`[plan]`、`[channel]`、`[HITL]`、`[persistence]`）。
- 流式文本/思考增量也通过 `log` 输出：`EventPrinter` 按行缓冲聚合后再写日志，避免逐 token 换行破坏可读性；思考内容使用 `[思考]` 前缀。

### 数据库与持久化

- 建表 DDL 只维护在 `starter/src/main/resources/db/schema-*.sql`，应用启动时只校验表结构、不自动建表；缺表必须快速失败并给出初始化提示。
- 权限表 DML 集中定义在 `PermissionSql`，模型配置表 DML 集中定义在 `ModelConfigSql`，统一使用 `?` 占位符与 `PreparedStatement` 绑定参数。
- 模型配置采用「数据库 `agentscope_model_config` 优先 + `demo.model.*` 兜底」，API Key 只以 `ENC1:` 前缀 AES-256-GCM 密文入库；加解密主口令与盐值通过环境变量 `AGENTSCOPE_MODEL_CRYPTO_PASSWORD` / `AGENTSCOPE_MODEL_CRYPTO_SALT`（或本地 `application-local.yml`）注入，禁止把明文 Key 或密钥写入代码、配置或日志。
- 模型配置更新接口位于 `org.example.scaffold.controller.model.ModelConfigController`，响应仅返回脱敏 Key；新增接口需补充对应 MockMvc 测试。
- 修改表结构时同步更新 `db/schema-*.sql`、README 与相关测试。
- `.agentscope/`、`.codegraph/` 及 `application-local.yml` 等本地文件不提交。

### Git

- 本仓库 Git 提交身份使用 GitHub 账号 `kute` <5119587+kute@users.noreply.github.com>（已通过仓库级 `git config` 配置），不要改用其他账号提交。
- 提交前确保代码可编译、相关测试通过，并确认没有把 API Key、本地数据库或 IDE 私有配置带入提交。
