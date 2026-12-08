#!/usr/bin/env bash
set -euo pipefail

# ==============================================================================
# SOJ 判题节点一键部署管理脚本
# 用法：
#   ./deploy.sh pull-images            # 预拉取 5 种语言判题基础镜像
#   ./deploy.sh up [single|cluster]    # 构建并启动单节点或双节点集群（默认 single）
#   ./deploy.sh down                   # 停止并清理判题节点容器
#   ./deploy.sh status                 # 查看容器运行状态并探测 /health
#   ./deploy.sh logs [service]         # 查看节点日志（默认 judge-node-1）
# ==============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

load_env() {
  if [[ ! -f ".env" ]]; then
    echo "[INFO] 未检测到 .env，已从 .env.example 自动生成，请检查 SANDBOX_AUTH_SECRET 等配置。"
    cp .env.example .env
  fi
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
}

require_docker() {
  if ! command -v docker >/dev/null 2>&1; then
    echo "[ERROR] 未找到 docker 命令，请先安装 Docker。" >&2
    exit 1
  fi
  if ! docker info >/dev/null 2>&1; then
    echo "[ERROR] Docker 守护进程未启动，请先启动 Docker。" >&2
    exit 1
  fi
}

pull_images() {
  load_env
  require_docker

  local images=(
    "${SANDBOX_DOCKER_JAVA_IMAGE:-eclipse-temurin:25-jdk-alpine}"
    "${SANDBOX_DOCKER_CPP_IMAGE:-gcc:14-bookworm}"
    "${SANDBOX_DOCKER_C_IMAGE:-gcc:14-bookworm}"
    "${SANDBOX_DOCKER_PYTHON_IMAGE:-python:3.12-alpine}"
    "${SANDBOX_DOCKER_GO_IMAGE:-golang:1.23-alpine}"
  )

  # 去重后逐一拉取（C 与 C++ 默认共享 gcc 镜像）
  local seen=""
  for img in "${images[@]}"; do
    if [[ " $seen " == *" $img "* ]]; then
      continue
    fi
    seen="$seen $img"
    echo "[PULL] 正在拉取判题镜像: $img"
    docker pull "$img"
  done
  echo "[OK] 全部判题基础镜像预热完成。"
}

prepare_work_dirs() {
  local base_dir="${SANDBOX_HOST_WORK_DIR:-/tmp/soj-sandbox-work}"
  mkdir -p "${base_dir}/node-1" "${base_dir}/node-2"
  chmod 755 "${base_dir}" "${base_dir}/node-1" "${base_dir}/node-2"
}

wait_healthy() {
  local port="$1"
  local label="$2"
  local url="http://127.0.0.1:${port}/health"
  echo -n "[WAIT] 等待 ${label} (${url}) 就绪"
  for _ in $(seq 1 30); do
    if curl -sf "$url" >/dev/null 2>&1; then
      echo " -> OK"
      return 0
    fi
    echo -n "."
    sleep 2
  done
  echo " -> TIMEOUT"
  echo "[WARN] ${label} 未在 60s 内就绪，请执行 ./deploy.sh logs ${label} 排查。" >&2
  return 1
}

cmd_up() {
  local mode="${1:-single}"
  load_env
  require_docker
  prepare_work_dirs

  if [[ "${SANDBOX_AUTH_SECRET:-}" == "soj-change-me-strong-secret" || "${SANDBOX_AUTH_SECRET:-}" == "soj-dev-secret-change-in-prod" ]]; then
    echo "[WARN] 当前仍在使用默认 SANDBOX_AUTH_SECRET，生产环境请务必在 .env 中替换为强随机密钥！"
  fi

  case "$mode" in
    single)
      echo "[UP] 启动单节点判题服务 (judge-node-1)..."
      docker compose up -d --build
      wait_healthy "${JUDGE_NODE_1_PORT:-8090}" "judge-node-1"
      ;;
    cluster)
      echo "[UP] 启动多节点判题集群 (judge-node-1 + judge-node-2)..."
      docker compose --profile cluster up -d --build
      wait_healthy "${JUDGE_NODE_1_PORT:-8090}" "judge-node-1"
      wait_healthy "${JUDGE_NODE_2_PORT:-8091}" "judge-node-2"
      ;;
    *)
      echo "[ERROR] 未知启动模式: $mode（仅支持 single 或 cluster）" >&2
      exit 1
      ;;
  esac
}

cmd_down() {
  require_docker
  docker compose --profile cluster down
  echo "[OK] 判题节点已停止。"
}

cmd_status() {
  load_env
  require_docker
  docker compose --profile cluster ps
  echo "--- 健康探测 ---"
  for pair in "judge-node-1:${JUDGE_NODE_1_PORT:-8090}" "judge-node-2:${JUDGE_NODE_2_PORT:-8091}"; do
    local name="${pair%%:*}"
    local port="${pair##*:}"
    if curl -sf "http://127.0.0.1:${port}/health" >/dev/null 2>&1; then
      echo "  [UP]   ${name} -> http://127.0.0.1:${port}/health"
    else
      echo "  [DOWN] ${name} -> http://127.0.0.1:${port}/health"
    fi
  done
}

cmd_logs() {
  require_docker
  local svc="${1:-judge-node-1}"
  docker compose --profile cluster logs -f --tail=200 "$svc"
}

case "${1:-help}" in
  pull-images) pull_images ;;
  up)          cmd_up "${2:-single}" ;;
  down)        cmd_down ;;
  status)      cmd_status ;;
  logs)        cmd_logs "${2:-judge-node-1}" ;;
  *)
    cat <<'EOF'
SOJ 判题节点部署脚本

用法:
  ./deploy.sh pull-images            预拉取 Java/C/C++/Python3/Go 判题基础镜像
  ./deploy.sh up [single|cluster]    构建并启动单节点(single)或双节点集群(cluster)
  ./deploy.sh down                   停止并移除判题节点容器
  ./deploy.sh status                 查看节点容器状态并探测 /health
  ./deploy.sh logs [service]         实时查看指定节点日志（默认 judge-node-1）
EOF
    ;;
esac
