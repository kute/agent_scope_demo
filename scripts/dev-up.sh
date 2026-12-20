#!/usr/bin/env bash
# 本地启动脚本：先用 Docker Compose 启动 Kafka 并等待健康检查通过，再以 docker profile 启动应用。
# SQLite 数据库随应用启动；首次运行前需按 README「数据库初始化」执行 schema 脚本。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# 若本地存在未提交的 .env，则导出其中的环境变量给 docker compose 与 Spring Boot。
if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source ./.env
  set +a
fi

echo "[dev-up] 启动 Kafka 并等待健康检查（docker compose up -d --wait）..."
docker compose up -d --wait

if ! docker compose ps --status running --services | grep -qx 'kafka'; then
  echo "[dev-up] Kafka 未处于运行状态，请执行 docker compose logs kafka 排查" >&2
  exit 1
fi

echo "[dev-up] Kafka 已就绪（${KAFKA_BOOTSTRAP_SERVERS:-localhost:9092}），启动应用（docker profile）..."
exec mvn -q -pl starter spring-boot:run -Dspring-boot.run.profiles=docker
