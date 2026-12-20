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
  chat_level      VARCHAR(16)  NULL,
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

-- ---------------------------------------------------------------------------
-- 表 4：长任务 run 状态表（JdbcAgentRunStore 读写，数据库是事实源）
-- status：QUEUED / RUNNING / COMPLETED / FAILED / CANCELLED
-- active_key：活跃态固定为 'ACTIVE'，终态为 NULL；唯一约束保证单会话仅一个活跃 run。
-- attempt 同时作为 fencing token，CAS 更新失败即表示被新 Worker 或 Reaper 抢占。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_run (
  run_id              VARCHAR(64)  NOT NULL PRIMARY KEY,
  session_id          VARCHAR(191) NOT NULL,
  user_id             VARCHAR(191) NOT NULL,
  status              VARCHAR(24)  NOT NULL,
  active_key          VARCHAR(16)           DEFAULT NULL,
  input_message_id    VARCHAR(64)           DEFAULT NULL,
  output_message_id   VARCHAR(64)           DEFAULT NULL,
  error_code          VARCHAR(64)           DEFAULT NULL,
  error_message       VARCHAR(512)          DEFAULT NULL,
  attempt             INTEGER      NOT NULL DEFAULT 0,
  max_attempts        INTEGER      NOT NULL DEFAULT 3,
  lease_owner         VARCHAR(128)          DEFAULT NULL,
  lease_until         BIGINT                DEFAULT NULL,
  cancel_requested    INTEGER      NOT NULL DEFAULT 0,
  idempotency_key     VARCHAR(128) NOT NULL,
  trace_id            VARCHAR(64)           DEFAULT NULL,
  usage_json          TEXT                  DEFAULT NULL,
  created_at          BIGINT       NOT NULL,
  started_at          BIGINT                DEFAULT NULL,
  finished_at         BIGINT                DEFAULT NULL,
  updated_at          BIGINT       NOT NULL,
  CONSTRAINT uq_agent_run_user_idempotency UNIQUE (user_id, idempotency_key),
  CONSTRAINT uq_agent_run_session_active UNIQUE (session_id, active_key)
);

CREATE INDEX IF NOT EXISTS idx_agent_run_session_status
  ON agent_run (session_id, status);

-- 会话列表按 (user_id, session_id) 聚合、按最近创建时间倒序，索引用于避免全表扫描。
CREATE INDEX IF NOT EXISTS idx_agent_run_user_created
  ON agent_run (user_id, created_at);

CREATE INDEX IF NOT EXISTS idx_agent_run_status_lease
  ON agent_run (status, lease_until);

-- ---------------------------------------------------------------------------
-- 表 5：会话消息表（JdbcConversationMessageStore 读写）
-- content_encrypted 只保存 ENC1: 前缀 AES-256-GCM 密文，不保存明文正文；
-- metadata_json 仅放 usage/model 等低敏摘要，不放密钥与正文。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS conversation_message (
  message_id         VARCHAR(64)  NOT NULL PRIMARY KEY,
  session_id         VARCHAR(191) NOT NULL,
  run_id             VARCHAR(64)           DEFAULT NULL,
  user_id            VARCHAR(191) NOT NULL,
  role               VARCHAR(16)  NOT NULL,
  content_encrypted  TEXT         NOT NULL,
  content_type       VARCHAR(32)  NOT NULL DEFAULT 'text',
  metadata_json      TEXT                  DEFAULT NULL,
  created_at         BIGINT       NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_conversation_message_session_created
  ON conversation_message (session_id, created_at);

CREATE INDEX IF NOT EXISTS idx_conversation_message_run
  ON conversation_message (run_id);

-- ---------------------------------------------------------------------------
-- 表 6：管理后台配置表（AdminConfigStore 读写）
-- 保存系统提示词、压缩策略、工具与技能启停等运行时覆盖项；值统一为字符串。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_admin_config (
  config_key    VARCHAR(64) NOT NULL PRIMARY KEY,
  config_value  TEXT        NOT NULL,
  updated_at    BIGINT      NOT NULL
);

-- ---------------------------------------------------------------------------
-- 表 7：管理后台自定义工具表（CustomRegistryStore 读写）
-- 保存管理页新增的 HTTP 型工具：名称、描述、入参 JSON Schema、请求方法、URL 模板、
-- 静态请求头与超时；enabled=0 表示暂不挂载。名称不得与项目内置工具重名。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_custom_tool (
  tool_name       VARCHAR(64)   NOT NULL PRIMARY KEY,
  description     VARCHAR(1024) NOT NULL,
  parameters_json TEXT          NOT NULL,
  http_method     VARCHAR(8)    NOT NULL DEFAULT 'GET',
  url_template    VARCHAR(1024) NOT NULL,
  headers_json    TEXT                   DEFAULT NULL,
  timeout_ms      INT           NOT NULL DEFAULT 10000,
  enabled         INT           NOT NULL DEFAULT 1,
  updated_at      BIGINT        NOT NULL
);

-- ---------------------------------------------------------------------------
-- 表 8：管理后台自定义技能表（CustomRegistryStore 读写）
-- 保存管理页新增的技能：名称、描述与 Markdown 正文；与内置技能同名时以数据库版本覆盖。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_custom_skill (
  skill_name  VARCHAR(64)   NOT NULL PRIMARY KEY,
  description VARCHAR(1024) NOT NULL,
  content     TEXT          NOT NULL,
  enabled     INT           NOT NULL DEFAULT 1,
  updated_at  BIGINT        NOT NULL
);

-- ---------------------------------------------------------------------------
-- 表 9：聊天附件元数据表（AttachmentStore 读写）
-- 只保存元数据与存储定位键，不保存字节；字节由 AttachmentStorage 策略负责
-- （当前内置 local 策略：{baseDir}/{yyyy-MM-dd}/{attachmentId}{ext}）。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_attachment (
  attachment_id VARCHAR(64)   NOT NULL PRIMARY KEY,
  user_id       VARCHAR(191)  NOT NULL,
  session_id    VARCHAR(191)           DEFAULT NULL,
  original_name VARCHAR(255)  NOT NULL,
  media_type    VARCHAR(128)  NOT NULL,
  size          BIGINT        NOT NULL,
  strategy      VARCHAR(32)   NOT NULL,
  storage_key   VARCHAR(512)  NOT NULL,
  created_at    BIGINT        NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_attachment_user ON agentscope_attachment (user_id, created_at);
