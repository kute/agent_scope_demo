-- ============================================================================
-- AgentScope 脚手架数据库初始化脚本（MySQL / MariaDB）
--
-- 使用方式：首次启动应用前执行一次（脚本可重复执行）。
--   mysql -h 127.0.0.1 -u root -p agent_demo < starter/src/main/resources/db/schema-mysql.sql
--
-- 说明：
--   1. 建表由部署方执行，应用启动时不再自动创建任何表；
--   2. agentscope_sessions 的表结构必须与 agentscope-extensions-jdbc 2.0.5 的
--      MysqlDialect#sessionStateCreateTableDdls 保持一致，升级扩展版本时请同步核对；
--   3. 大文本列使用 LONGTEXT，避免 TEXT（64KB）放不下完整对话历史。
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 表 1：AgentState 状态表（官方 JdbcAgentStateStore 读写）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_sessions (
  session_id  VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
  state_key   VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
  item_index  INT          NOT NULL DEFAULT 0,
  state_data  LONGTEXT     NOT NULL,
  version     BIGINT       NOT NULL DEFAULT 0,
  created_at  DATETIME     DEFAULT CURRENT_TIMESTAMP,
  updated_at  DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (session_id, state_key, item_index),
  INDEX idx_agentscope_sessions_session (session_id)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 2：会话权限状态表（JdbcPermissionStateStore 读写）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_permission_state (
  user_id         VARCHAR(191) NOT NULL,
  session_id      VARCHAR(191) NOT NULL,
  mode            VARCHAR(32)  NOT NULL,
  permission_data LONGTEXT     NOT NULL,
  chat_level      VARCHAR(16)  NULL,
  updated_at      BIGINT       NOT NULL,
  PRIMARY KEY (user_id, session_id)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 3：模型配置表（JdbcModelConfigStore 读写）
-- 单条默认配置，主键固定为 1；字段为空表示继承 demo.model.* 兜底配置。
-- api_key_encrypted 只保存 ENC1: 前缀的 AES-256-GCM 密文，不保存明文。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_model_config (
  id                INT          NOT NULL,
  provider          VARCHAR(32)  NOT NULL DEFAULT '',
  model_name        VARCHAR(128) NOT NULL DEFAULT '',
  base_url          VARCHAR(512) DEFAULT NULL,
  api_key_encrypted TEXT         DEFAULT NULL,
  stream            TINYINT      DEFAULT NULL,
  enabled           TINYINT      NOT NULL DEFAULT 1,
  updated_at        BIGINT       NOT NULL,
  updated_by        VARCHAR(64)  DEFAULT NULL,
  PRIMARY KEY (id)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 4：长任务 run 状态表（MySQL 兼容脚本；本地默认仍使用 SQLite）
-- 唯一约束 (user_id, idempotency_key) 保证幂等，唯一约束 (session_id, active_key)
-- 保证单会话单活跃 run（活跃态 active_key='ACTIVE'，终态 NULL，MySQL 唯一索引允许多个 NULL）。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_run (
  run_id              VARCHAR(64)  NOT NULL,
  session_id          VARCHAR(191) NOT NULL,
  user_id             VARCHAR(191) NOT NULL,
  status              VARCHAR(24)  NOT NULL,
  active_key          VARCHAR(16)  DEFAULT NULL,
  input_message_id    VARCHAR(64)  DEFAULT NULL,
  output_message_id   VARCHAR(64)  DEFAULT NULL,
  error_code          VARCHAR(64)  DEFAULT NULL,
  error_message       VARCHAR(512) DEFAULT NULL,
  attempt             INT          NOT NULL DEFAULT 0,
  max_attempts        INT          NOT NULL DEFAULT 3,
  lease_owner         VARCHAR(128) DEFAULT NULL,
  lease_until         BIGINT       DEFAULT NULL,
  cancel_requested    TINYINT      NOT NULL DEFAULT 0,
  idempotency_key     VARCHAR(128) NOT NULL,
  trace_id            VARCHAR(64)  DEFAULT NULL,
  usage_json          LONGTEXT     DEFAULT NULL,
  created_at          BIGINT       NOT NULL,
  started_at          BIGINT       DEFAULT NULL,
  finished_at         BIGINT       DEFAULT NULL,
  updated_at          BIGINT       NOT NULL,
  PRIMARY KEY (run_id),
  UNIQUE KEY uq_agent_run_user_idempotency (user_id, idempotency_key),
  UNIQUE KEY uq_agent_run_session_active (session_id, active_key),
  KEY idx_agent_run_session_status (session_id, status),
  KEY idx_agent_run_user_created (user_id, created_at),
  KEY idx_agent_run_status_lease (status, lease_until)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 5：会话消息表（MySQL 兼容脚本）
-- content_encrypted 只保存 ENC1: 前缀 AES-256-GCM 密文。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS conversation_message (
  message_id         VARCHAR(64)  NOT NULL,
  session_id         VARCHAR(191) NOT NULL,
  run_id             VARCHAR(64)  DEFAULT NULL,
  user_id            VARCHAR(191) NOT NULL,
  role               VARCHAR(16)  NOT NULL,
  content_encrypted  LONGTEXT     NOT NULL,
  content_type       VARCHAR(32)  NOT NULL DEFAULT 'text',
  metadata_json      LONGTEXT     DEFAULT NULL,
  created_at         BIGINT       NOT NULL,
  PRIMARY KEY (message_id),
  KEY idx_conversation_message_session_created (session_id, created_at),
  KEY idx_conversation_message_run (run_id)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 6：管理后台配置表（MySQL 兼容脚本）
-- 保存系统提示词、压缩策略、工具与技能启停等运行时覆盖项；值统一为字符串。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_admin_config (
  config_key    VARCHAR(64)  NOT NULL,
  config_value  LONGTEXT     NOT NULL,
  updated_at    BIGINT       NOT NULL,
  PRIMARY KEY (config_key)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 7：管理后台自定义工具表（MySQL 兼容脚本）
-- 保存管理页新增的 HTTP 型工具：名称、描述、入参 JSON Schema、请求方法、URL 模板、
-- 静态请求头与超时；enabled=0 表示暂不挂载。名称不得与项目内置工具重名。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_custom_tool (
  tool_name       VARCHAR(64)   NOT NULL,
  description     VARCHAR(1024) NOT NULL,
  parameters_json LONGTEXT      NOT NULL,
  http_method     VARCHAR(8)    NOT NULL DEFAULT 'GET',
  url_template    VARCHAR(1024) NOT NULL,
  headers_json    LONGTEXT               DEFAULT NULL,
  timeout_ms      INT           NOT NULL DEFAULT 10000,
  enabled         TINYINT(1)    NOT NULL DEFAULT 1,
  updated_at      BIGINT        NOT NULL,
  PRIMARY KEY (tool_name)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 8：管理后台自定义技能表（MySQL 兼容脚本）
-- 保存管理页新增的技能：名称、描述与 Markdown 正文；与内置技能同名时以数据库版本覆盖。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_custom_skill (
  skill_name  VARCHAR(64)   NOT NULL,
  description VARCHAR(1024) NOT NULL,
  content     LONGTEXT      NOT NULL,
  enabled     TINYINT(1)    NOT NULL DEFAULT 1,
  updated_at  BIGINT        NOT NULL,
  PRIMARY KEY (skill_name)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- 表 9：聊天附件元数据表（MySQL 兼容脚本）
-- 只保存元数据与存储定位键，不保存字节；字节由 AttachmentStorage 策略负责。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agentscope_attachment (
  attachment_id VARCHAR(64)   NOT NULL,
  user_id       VARCHAR(191)  NOT NULL,
  session_id    VARCHAR(191)           DEFAULT NULL,
  original_name VARCHAR(255)  NOT NULL,
  media_type    VARCHAR(128)  NOT NULL,
  size          BIGINT        NOT NULL,
  strategy      VARCHAR(32)   NOT NULL,
  storage_key   VARCHAR(512)  NOT NULL,
  created_at    BIGINT        NOT NULL,
  PRIMARY KEY (attachment_id),
  KEY idx_attachment_user (user_id, created_at)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
