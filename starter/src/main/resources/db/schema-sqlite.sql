-- ============================================================================
-- AgentScope 脚手架数据库初始化脚本（SQLite）
--
-- 使用方式：首次启动应用前执行一次（脚本可重复执行）。
--   mkdir -p .agentscope
--   sqlite3 .agentscope/agentscope.db < starter/src/main/resources/db/schema-sqlite.sql
--
-- 说明：
--   1. 建表由部署方执行，应用启动时不再自动创建任何表；
--   2. agentscope_sessions 的表结构必须与 agentscope-extensions-jdbc 2.0.5 的
--      SqliteDialect#sessionStateCreateTableDdls 保持一致，升级扩展版本时请同步核对；
--   3. 其他数据库可参考同目录下的 schema-mysql.sql，按目标方言调整列类型后执行。
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 表 1：AgentState 状态表（官方 JdbcAgentStateStore 读写）
-- 保存会话上下文、压缩摘要、权限上下文、任务与计划模式上下文等 JSON。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_sessions (
  session_id  TEXT    NOT NULL,
  state_key   TEXT    NOT NULL,
  item_index  INTEGER NOT NULL DEFAULT 0,
  state_data  TEXT    NOT NULL,
  version     INTEGER NOT NULL DEFAULT 0,
  created_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  updated_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (session_id, state_key, item_index)
);

CREATE INDEX IF NOT EXISTS agentscope_sessions_session_idx
  ON agentscope_sessions (session_id);

-- ---------------------------------------------------------------------------
-- 表 2：会话权限状态表（JdbcPermissionStateStore 读写）
-- 按 (user_id, session_id) 保存权限模式、规则与工作目录；mode 冗余成列便于运维查询。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_permission_state (
  user_id         VARCHAR(191) NOT NULL,
  session_id      VARCHAR(191) NOT NULL,
  mode            VARCHAR(32)  NOT NULL,
  permission_data TEXT         NOT NULL,
  updated_at      BIGINT       NOT NULL,
  PRIMARY KEY (user_id, session_id)
);

-- ---------------------------------------------------------------------------
-- 表 3：模型配置表（JdbcModelConfigStore 读写）
-- 单条默认配置，主键固定为 1；字段为空表示继承 demo.model.* 兜底配置。
-- api_key_encrypted 只保存 ENC1: 前缀的 AES-256-GCM 密文，不保存明文。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_model_config (
  id                INTEGER      NOT NULL PRIMARY KEY,
  provider          VARCHAR(32)  NOT NULL DEFAULT '',
  model_name        VARCHAR(128) NOT NULL DEFAULT '',
  base_url          VARCHAR(512),
  api_key_encrypted TEXT,
  stream            INTEGER,
  enabled           INTEGER      NOT NULL DEFAULT 1,
  updated_at        BIGINT       NOT NULL,
  updated_by        VARCHAR(64)
);
