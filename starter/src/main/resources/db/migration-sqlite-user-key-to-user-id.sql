-- ============================================================================
-- 旧版权限表结构迁移（SQLite）：user_key -> user_id
--
-- 适用版本：旧库中 agentscope_permission_state 的主键列为 user_key。
-- 使用方式（仅需执行一次，执行前请先备份数据库文件）：
--   cp .agentscope/agentscope.db .agentscope/agentscope.db.bak
--   sqlite3 .agentscope/agentscope.db \
--     < starter/src/main/resources/db/migration-sqlite-user-key-to-user-id.sql
--
-- 说明：
--   1. 仅重命名列，保留已有权限记录（SQLite 会自动更新主键定义）；
--   2. 要求 SQLite 3.25+（ALTER TABLE ... RENAME COLUMN）；
--   3. 迁移完成后应用启动校验（PermissionSql.PROBE）即可通过。
-- ============================================================================

ALTER TABLE agentscope_permission_state
  RENAME COLUMN user_key TO user_id;
