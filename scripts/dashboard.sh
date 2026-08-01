#!/usr/bin/env bash
# DistributedSky Edge Control Center 启停脚本。
# 启动前扫描 25542 端口占用；自动生成/读取 DSKY_DASHBOARD_TOKEN；
# 不触碰任何 Minecraft 进程。仅启动 Node Dashboard。
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "${PROJECT_DIR}/scripts/process-common.sh"
RUN_ROOT="${PROJECT_DIR}/run-live"
SECRETS_DIR="${RUN_ROOT}/secrets"
TOKEN_FILE="${SECRETS_DIR}/dsky-dashboard.token"
PIDS_DIR="${RUN_ROOT}/pids"
DASH_PID="${PIDS_DIR}/dashboard.pid"
DASH_DIR="${PROJECT_DIR}/dashboard"
HOST="${DSKY_DASHBOARD_HOST:-0.0.0.0}"
PORT="${DSKY_DASHBOARD_PORT:-25542}"

detect_lan_ip() {
  ip -4 route get 1.1.1.1 2>/dev/null \
    | awk '{for (i=1; i<=NF; i++) if ($i == "src") {print $(i+1); exit}}'
}

LAN_IP="${DSKY_LAN_IP:-$(detect_lan_ip)}"
if [[ ! "${LAN_IP}" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]]; then
  LAN_IP=127.0.0.1
fi

usage() {
  cat <<EOF
用法: $0 <start|stop|restart|status>

  start    扫描 ${PORT} 端口占用 → 生成/读取 Token → 后台启动 Node Dashboard
  stop     仅停止 Dashboard（不影响 Central/Worker）
  restart  stop 然后 start
  status   检查 Dashboard 是否在线

环境变量:
  DSKY_DASHBOARD_TOKEN   覆盖 Token（不设则使用/生成 ${TOKEN_FILE}）
  DSKY_DASHBOARD_HOST    监听主机（默认 0.0.0.0）
  DSKY_DASHBOARD_PORT    监听端口（默认 25542）
EOF
}

port_in_use() {
  ss -ltnH 2>/dev/null | awk -v s=":${1}" '$4 ~ s"$" {f=1} END{exit !f}'
}

ensure_token() {
  mkdir -p "${SECRETS_DIR}"
  if [[ -n "${DSKY_DASHBOARD_TOKEN:-}" ]]; then
    # 使用环境变量提供的 Token，不写文件
    return 0
  fi
  if [[ ! -f "${TOKEN_FILE}" ]]; then
    umask 077
    openssl rand -hex 24 > "${TOKEN_FILE}"
    chmod 600 "${TOKEN_FILE}"
    echo "[dashboard] 已自动生成 Token 并写入 ${TOKEN_FILE}" >&2
  fi
  chmod 600 "${TOKEN_FILE}" 2>/dev/null || true
}

dash_pid_live() {
  local pid
  pid="$(dsky_read_pid "${DASH_PID}" 2>/dev/null || true)"
  [[ -n "${pid}" ]] && dsky_verify_pid_command "${pid}" "${DASH_DIR}" 'node server.mjs'
}

start_dash() {
  local recorded
  recorded="$(dsky_read_pid "${DASH_PID}" 2>/dev/null || true)"
  if dash_pid_live; then
    echo "Dashboard 已在运行 (pid ${recorded})" >&2
    return 1
  fi
  if [[ -n "${recorded}" ]] && dsky_pid_exists "${recorded}"; then
    echo "Dashboard PID ${recorded} 属于其他进程，拒绝覆盖" >&2
    return 1
  fi
  dsky_clear_pid_file "${DASH_PID}"
  if port_in_use "${PORT}"; then
    echo "拒绝启动：端口 ${PORT} 已被占用：" >&2
    ss -ltnpH 2>/dev/null | awk -v s=":${PORT}" '$4 ~ s"$" {print}' >&2 || true
    return 1
  fi
  command -v node >/dev/null || { echo "未找到 node（需要 Node.js >=22）" >&2; return 1; }
  ensure_token
  mkdir -p "${PIDS_DIR}"
  local work_dir="${DASH_DIR}"
  (
    cd "${work_dir}"
    exec setsid env \
      DSKY_DASHBOARD_TOKEN="${DSKY_DASHBOARD_TOKEN:-$(cat "${TOKEN_FILE}" 2>/dev/null || true)}" \
      DSKY_DASHBOARD_HOST="${HOST}" \
      DSKY_DASHBOARD_PORT="${PORT}" \
      node server.mjs
  ) >> "${RUN_ROOT}/logs/dashboard.log" 2>&1 &
  printf '%s\n' "$!" > "${DASH_PID}"
  # 等待监听
  local deadline=$((SECONDS + 10))
  while (( SECONDS < deadline )); do
    if port_in_use "${PORT}"; then
      echo "[dashboard] 监听 http://${HOST}:${PORT}"
      [[ -f "${TOKEN_FILE}" ]] && echo "[dashboard] Token: ${TOKEN_FILE}"
      echo "[dashboard] 局域网访问: http://${LAN_IP}:${PORT}"
      echo "[dashboard] 日志: ${RUN_ROOT}/logs/dashboard.log"
      return 0
    fi
    dash_pid_live || { echo "Dashboard 进程已退出，请查看日志: tail -f ${RUN_ROOT}/logs/dashboard.log" >&2; return 1; }
    sleep 0.25
  done
  echo "Dashboard 10s 内未开始监听 ${PORT}" >&2
  return 1
}

stop_dash() {
  local pid
  pid="$(dsky_read_pid "${DASH_PID}" 2>/dev/null || true)"
  if [[ -z "${pid}" ]]; then
    echo "Dashboard 未运行"
    dsky_clear_pid_file "${DASH_PID}"
    return 0
  fi
  if ! dsky_verify_pid_command "${pid}" "${DASH_DIR}" 'node server.mjs'; then
    if dsky_pid_exists "${pid}"; then
      echo "Dashboard PID ${pid} 属于其他进程，未发送信号" >&2
      return 1
    fi
    echo "Dashboard PID 已失效，清理记录"
    dsky_clear_pid_file "${DASH_PID}"
    return 0
  fi
  kill -TERM "${pid}" 2>/dev/null || true
  local deadline=$((SECONDS + 8))
  while dsky_verify_pid_command "${pid}" "${DASH_DIR}" 'node server.mjs' \
      && (( SECONDS < deadline )); do sleep 0.2; done
  if dsky_verify_pid_command "${pid}" "${DASH_DIR}" 'node server.mjs'; then
    echo "Dashboard 8s 未退出，强制结束" >&2
    kill -KILL "${pid}" 2>/dev/null || true
  fi
  dsky_clear_pid_file "${DASH_PID}"
  echo "Dashboard 已停止"
}

status_dash() {
  if dash_pid_live; then
    echo "Dashboard 在线 (pid $(<"${DASH_PID}")) http://${HOST}:${PORT}"
    return 0
  fi
  echo "Dashboard 离线"
  dsky_clear_pid_file "${DASH_PID}"
  return 1
}

main() {
  local action="${1:-}"
  case "${action}" in
    start) start_dash ;;
    stop) stop_dash ;;
    restart) stop_dash && start_dash ;;
    status) status_dash ;;
    *) usage; exit 2 ;;
  esac
}

main "$@"
