-- ============================================================================
-- 旧版权限表结构迁移（MySQL / MariaDB）：user_key -> user_id
--
-- 适用版本：旧库中 agentscope_permission_state 的主键列为 user_key。
-- 使用方式（仅需执行一次，执行前请先备份数据库）：
--   mysql -h 127.0.0.1 -u root -p agent_demo \
--     < starter/src/main/resources/db/migration-mysql-user-key-to-user-id.sql
--
-- 说明：
--   1. 使用 CHANGE COLUMN 保留原列类型与 NOT NULL 约束，兼容 MySQL 5.7/8.x 与 MariaDB；
--   2. 仅重命名列，保留已有权限记录（MySQL 会自动更新主键定义）；
--   3. 迁移完成后应用启动校验（PermissionSql.PROBE）即可通过。
-- ============================================================================

ALTER TABLE agentscope_permission_state
  CHANGE COLUMN user_key user_id VARCHAR(191) NOT NULL;
