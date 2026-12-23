-- 技能市场 PostgreSQL 仓库建表脚本（与 agentscope-extensions-skill-postgresql-repository 2.0.5 表结构一致）。
-- 应用不会自动建表；启用 demo.agent.skills.market.repositories[].postgresql 前需手工执行本脚本。

CREATE SCHEMA IF NOT EXISTS agentscope;

CREATE TABLE IF NOT EXISTS agentscope.agentscope_skills (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(255) NOT NULL UNIQUE,
    description TEXT NOT NULL,
    skill_content TEXT NOT NULL,
    source VARCHAR(255) NOT NULL,
    metadata_json TEXT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS agentscope.agentscope_skill_resources (
    id BIGINT NOT NULL,
    resource_path VARCHAR(500) NOT NULL,
    resource_content TEXT NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id, resource_path),
    FOREIGN KEY (id) REFERENCES agentscope.agentscope_skills(id) ON DELETE CASCADE
);
