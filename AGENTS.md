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
- Agent 装配以 AgentScope 2.0.5 官方 Builder API 为主；Spring 负责配置绑定、Bean 生命周期与条件装配。
- 分层约定：
  - `org.example.scaffold.*`：脚手架层（Agent 装配、持久化、状态裁剪、工作区准备钩子，以及示例工具/中间件）；
  - `org.example.demo.*`：仅放演示初始化与演示运行内容（示例工作区、默认权限模板、演示运行器、Channel 演示）。不要把演示初始化逻辑放进 `scaffold`。

## 常用命令

```bash
# 运行测试
mvn -pl starter test

# 首次启动前初始化默认 SQLite 数据库（应用不会自动建表）
mkdir -p .agentscope
sqlite3 .agentscope/agentscope.db < starter/src/main/resources/db/schema-sqlite.sql

# 启动演示（默认引导式；--chat 为交互对话）
mvn -q -pl starter spring-boot:run
mvn -q -pl starter spring-boot:run -Dspring-boot.run.arguments=--chat
```

## 编码约定

### 日志

- 统一使用 Lombok `@Slf4j`（`lombok.extern.slf4j.Slf4j`）的 `log` 输出日志，禁止使用 `System.out` / `System.err` / `printStackTrace`。
- 日志使用 `{}` 占位符，保持 `[tag]` 前缀与文案风格一致（如 `[事件]`、`[audit]`、`[workspace]`、`[state]`、`[plan]`、`[channel]`、`[HITL]`、`[persistence]`）。
- 流式文本/思考增量也通过 `log` 输出：`EventPrinter` 按行缓冲聚合后再写日志，避免逐 token 换行破坏可读性；思考内容使用 `[思考]` 前缀。

### 数据库与持久化

- 建表 DDL 只维护在 `starter/src/main/resources/db/schema-*.sql`，应用启动时只校验表结构、不自动建表；缺表或旧结构必须快速失败并给出迁移提示。
- 权限表 DML 集中定义在 `PermissionSql`，统一使用 `?` 占位符与 `PreparedStatement` 绑定参数。
- 修改表结构时同步更新 `db/schema-*.sql`、迁移脚本（`db/migration-*.sql`）、README 与相关测试。
- `.agentscope/`、`.codegraph/` 及 `application-local.yml` 等本地文件不提交。

### Git

- 本仓库 Git 提交身份使用 GitHub 账号 `kute` <5119587+kute@users.noreply.github.com>（已通过仓库级 `git config` 配置），不要改用其他账号提交。
- 提交前确保代码可编译、相关测试通过，并确认没有把 API Key、本地数据库或 IDE 私有配置带入提交。
