#!/bin/bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"
FRONTEND_URL="http://127.0.0.1:5173"
BACKEND_URL="http://127.0.0.1:8080"
LOG_DIR="$PROJECT_DIR/.local-run"
backend_pid=""
frontend_pid=""

cleanup() {
  [[ -z "$frontend_pid" ]] || kill "$frontend_pid" 2>/dev/null || true
  [[ -z "$backend_pid" ]] || kill "$backend_pid" 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 0' INT TERM HUP

fail() {
  printf '\n%s\n按回车关闭窗口。\n' "$1" >&2
  if [[ -t 0 ]]; then read -r _ || true; fi
  exit 1
}

frontend_ready() {
  curl -fsS --max-time 2 "$FRONTEND_URL/" 2>/dev/null | grep -Fq '<title>盘它K · 盲盘训练</title>'
}

backend_ready() {
  curl -sS --max-time 2 "$1/api/sessions/00000000-0000-0000-0000-000000000000" 2>/dev/null |
    grep -Fq '"训练局不存在"'
}

if frontend_ready && backend_ready "$FRONTEND_URL"; then
  open "$FRONTEND_URL"
  exit 0
fi

# Finder 启动的终端不一定加载平时的 Node 和 Java 环境。
if ! command -v npm >/dev/null && [[ -s "${NVM_DIR:-$HOME/.nvm}/nvm.sh" ]]; then
  set +u
  source "${NVM_DIR:-$HOME/.nvm}/nvm.sh" || true
  set -u
fi
if [[ -z "${JAVA_HOME:-}" ]]; then
  JAVA_HOME="$(/usr/libexec/java_home -v '17+' 2>/dev/null || true)"
  if [[ -n "$JAVA_HOME" ]]; then export JAVA_HOME; fi
fi
for tool in java mvn node npm; do
  command -v "$tool" >/dev/null || fail "缺少 $tool。请按 README 安装所需工具后再双击。"
done

mkdir -p "$LOG_DIR"
wait_for_service() {
  local pid="$1" log="$2"
  shift 2
  local attempt
  for ((attempt = 0; attempt < 60; attempt++)); do
    if "$@"; then return 0; fi
    kill -0 "$pid" 2>/dev/null || break
    sleep 1
  done
  tail -n 20 "$log" >&2 || true
  fail "服务启动失败。完整日志位于 $log"
}

if ! backend_ready "$BACKEND_URL"; then
  printf '正在构建后端，首次运行可能需要下载依赖…\n'
  (cd "$PROJECT_DIR/backend" && mvn -q -DskipTests package) ||
    fail '后端构建失败，请查看上方错误。'
  (
    cd "$PROJECT_DIR/backend"
    exec java -jar target/pan-ta-k-0.1.0.jar --server.address=127.0.0.1 --server.port=8080
  ) > "$LOG_DIR/backend.log" 2>&1 &
  backend_pid=$!
  wait_for_service "$backend_pid" "$LOG_DIR/backend.log" backend_ready "$BACKEND_URL"
fi

if ! frontend_ready; then
  printf '正在检查前端依赖…\n'
  (
    cd "$PROJECT_DIR/frontend"
    if [[ ! -x node_modules/.bin/vite || ! -f node_modules/.package-lock.json || package-lock.json -nt node_modules/.package-lock.json ]]; then
      npm ci
    fi
  ) || fail '前端依赖安装失败，请查看上方错误。'
  (
    cd "$PROJECT_DIR/frontend"
    exec node node_modules/vite/bin/vite.js --port 5173
  ) > "$LOG_DIR/frontend.log" 2>&1 &
  frontend_pid=$!
  wait_for_service "$frontend_pid" "$LOG_DIR/frontend.log" frontend_ready
fi

backend_ready "$FRONTEND_URL" || fail '网页无法连接盘它K后端，请检查前端端口和代理配置。'
open "$FRONTEND_URL"
printf '\n盘它K已启动。关闭此窗口或按 Ctrl+C 可停止本次启动的服务。\n'
wait
