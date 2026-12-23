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

# 固定使用 JDK 17：项目要求 JDK 17+（class file version 61），且 Maven 自身也必须跑在 17+ 上，
# 否则加载 spring-boot-maven-plugin 会抛 UnsupportedClassVersionError
# （class file version 61.0，this version of the Java Runtime only recognizes class file versions up to 52.0）。
JAVA_17_HOME="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
if [[ -z "$JAVA_17_HOME" ]]; then
  echo "[dev-up] 未找到 JDK 17，请先安装（项目要求 JDK 17+）" >&2
  exit 1
fi
export JAVA_HOME="$JAVA_17_HOME"
export PATH="${JAVA_HOME}/bin:${PATH}"
echo "[dev-up] 使用 JDK 17：${JAVA_HOME}"

echo "[dev-up] 启动 Kafka 并等待健康检查（docker compose up -d --wait）..."
docker compose up -d --wait

if ! docker compose ps --status running --services | grep -qx 'kafka'; then
  echo "[dev-up] Kafka 未处于运行状态，请执行 docker compose logs kafka 排查" >&2
  exit 1
fi
if ! docker compose ps --status running --services | grep -qx 'redis'; then
  echo "[dev-up] Redis 未处于运行状态，请执行 docker compose logs redis 排查" >&2
  exit 1
fi

echo "[dev-up] Kafka 已就绪（${KAFKA_BOOTSTRAP_SERVERS:-localhost:9092}），启动应用（docker profile）..."
exec mvn -q -pl starter spring-boot:run -Dspring-boot.run.profiles=local
