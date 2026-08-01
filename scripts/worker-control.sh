#!/usr/bin/env bash
# Safe single-Worker control. workerId is a strict whitelist; no shell
# interpolation of arbitrary values. Launch parameters are taken verbatim
# from scripts/start-lan-demo.sh (same classpath / log4j / env) to avoid
# parameter drift.
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "${PROJECT_DIR}/scripts/process-common.sh"
cd "${PROJECT_DIR}"
RUN_ROOT="${PROJECT_DIR}/run-live"
PIDS_DIR="${RUN_ROOT}/pids"
LOGS_DIR="${RUN_ROOT}/logs"
SECRETS_DIR="${RUN_ROOT}/secrets"
TLS_PASSWORD_FILE="${SECRETS_DIR}/tls-password"

WORKER_IDS=(worker-a worker-b worker-c)
declare -A SHARD_OF=( [worker-a]=shard-a [worker-b]=shard-b [worker-c]=shard-c )

usage() {
  cat <<EOF
用法: $0 <start|stop|pause|resume|status|pid-check> <worker-a|worker-b|worker-c> [duration]

  start      启动一台 Worker（复用已有 TLS/config/classpath）
  stop       向 FIFO 发送 stop，等待退出，最多 35s，无 SIGKILL
  pause      SIGSTOP（默认 5s，仅用于演示，<=8s）
  resume     SIGCONT
  status     打印 PID 与进程校验
  pid-check  仅校验 PID 身份（cmdline + cwd），退出码 0/1

仅接受白名单内 workerId；绝不拼接任意 Shell 命令。
EOF
}

is_allowed_worker() {
  local id="$1"
  for w in "${WORKER_IDS[@]}"; do [[ "$w" == "$id" ]] && return 0; done
  return 1
}

pid_is_live() {
    local file="$1"
    local pid
    pid="$(dsky_read_pid "${file}" 2>/dev/null || true)"
    [[ -n "${pid}" ]] && dsky_pid_exists "${pid}"
}

verify_pid_identity() {
  # Verify a PID is really the named DistributedSky worker by checking cmdline
  # contains KnotServer and cwd points at run-live/<workerId>. We do NOT read
  # /proc/<pid>/environ (it may hold keystore passwords).
  dsky_verify_server_pid "$1" "$2"
}

require_free_port_check() {
  # Worker 启动后使用 server-port=0（随机/不监听），不必预检游戏端口。
  : # 占位，避免未来误加全局端口检查
}

launch_worker() {
  local worker_id="$1"
  local worker_dir="${RUN_ROOT}/${worker_id}"
  local pid_file="${PIDS_DIR}/${worker_id}.pid"
  local keeper_file="${PIDS_DIR}/${worker_id}-stdin.pid"
  local fifo="${worker_dir}/console.fifo"
  local log="${LOGS_DIR}/${worker_id}.log"
  local cp_file="${PROJECT_DIR}/worker/build/integration/classpath.txt"
  local log4j="${PROJECT_DIR}/.gradle/loom-cache/projects/worker/log4j.xml"

  [[ -f "${TLS_PASSWORD_FILE}" ]] || { echo "缺少 ${TLS_PASSWORD_FILE}；请先运行 scripts/start-lan-demo.sh" >&2; exit 1; }
  [[ -f "${cp_file}" ]] || { echo "缺少 classpath: ${cp_file}；请先 ./gradlew :worker:writeIntegrationClasspath" >&2; exit 1; }
  [[ -f "${log4j}" ]] || { echo "缺少 log4j 配置: ${log4j}" >&2; exit 1; }
  [[ -d "${worker_dir}/config" ]] || { echo "缺少 ${worker_dir}/config；请先运行 scripts/start-lan-demo.sh 完成初始化" >&2; exit 1; }
  [[ -f "${worker_dir}/config/worker.p12" ]] || { echo "缺少 worker TLS keystore" >&2; exit 1; }

  local existing_pid
  existing_pid="$(dsky_read_pid "${pid_file}" 2>/dev/null || true)"
  if [[ -n "${existing_pid}" ]]; then
    if verify_pid_identity "${existing_pid}" "${worker_dir}"; then
      echo "${worker_id} 已在运行 (pid ${existing_pid})" >&2
      exit 1
    elif dsky_pid_exists "${existing_pid}"; then
      echo "PID ${existing_pid} 不属于 ${worker_id}，拒绝覆盖" >&2
      exit 1
    fi
    dsky_clear_pid_file "${pid_file}"
  fi

  local password
  password="$(<"${TLS_PASSWORD_FILE}")"

  mkdir -p "${PIDS_DIR}" "${LOGS_DIR}"
  dsky_stop_keeper "${keeper_file}" "${PROJECT_DIR}" || exit 1
  [[ -p "${fifo}" ]] || mkfifo "${fifo}"
  # FIFO 需要 keeper 保持读端，否则写端会 EOF。
  setsid tail -f /dev/null > "${fifo}" 2>/dev/null &
  printf '%s\n' "$!" > "${keeper_file}"

  local classpath
  classpath="$(<"${cp_file}")"
  (
    cd "${worker_dir}"
    exec setsid env \
      DSKY_WORKER_KEYSTORE_PASSWORD="${password}" \
      DSKY_WORKER_TRUSTSTORE_PASSWORD="${password}" \
      java -Xms256M -Xmx1G \
      -Dfabric.development=true \
      -Dfabric.defaultModDistributionNamespace=official \
      -Dfabric.defaultMixinRemapType=static \
      -Dlog4j.configurationFile="${log4j}" \
      -cp "${classpath}" \
      net.fabricmc.loader.impl.launch.knot.KnotServer nogui
  ) < "${fifo}" >> "${log}" 2>&1 &
  printf '%s\n' "$!" > "${pid_file}"
  echo "${worker_id} 已启动 pid=$(<"${pid_file}") log=${log}"
  echo "注意：进程级启动完成不代表 Worker 已接管 Shard。由 Dashboard 等待 mTLS 连接与首帧提交后判定成功。"
}

stop_worker() {
  local worker_id="$1"
  local worker_dir="${RUN_ROOT}/${worker_id}"
  local pid_file="${PIDS_DIR}/${worker_id}.pid"
  local fifo="${worker_dir}/console.fifo"
  dsky_stop_server "${worker_id}" "${worker_dir}" "${pid_file}" "${fifo}" "${PIDS_DIR}/${worker_id}-stdin.pid" "${PROJECT_DIR}" 30 5 false
}

pause_worker() {
  local worker_id="$1"; local duration="${2:-5}"
  [[ "${duration}" =~ ^[0-9]+$ ]] || { echo "duration 必须为数字" >&2; exit 2; }
  (( duration < 1 || duration > 8 )) && { echo "duration 必须在 1..8 之间（避免租约过期）" >&2; exit 2; }
  local pid_file="${PIDS_DIR}/${worker_id}.pid"; local pid
  pid="$(cat "${pid_file}" 2>/dev/null || true)"
  verify_pid_identity "${pid}" "${RUN_ROOT}/${worker_id}" || { echo "${worker_id} 离线或 PID 不匹配" >&2; exit 1; }
  kill -STOP "${pid}" 2>/dev/null || { echo "SIGSTOP 失败" >&2; exit 1; }
  echo "${worker_id} 已暂停 (pid ${pid})，${duration}s 后由调用方恢复"
}

resume_worker() {
  local worker_id="$1"
  local pid_file="${PIDS_DIR}/${worker_id}.pid"; local pid
  pid="$(cat "${pid_file}" 2>/dev/null || true)"
  verify_pid_identity "${pid}" "${RUN_ROOT}/${worker_id}" || { echo "${worker_id} 离线或 PID 不匹配" >&2; exit 1; }
  kill -CONT "${pid}" 2>/dev/null || { echo "SIGCONT 失败" >&2; exit 1; }
  echo "${worker_id} 已恢复 (pid ${pid})"
}

status_worker() {
  local worker_id="$1"
  local pid_file="${PIDS_DIR}/${worker_id}.pid"; local pid
  pid="$(cat "${pid_file}" 2>/dev/null || true)"
  if [[ -z "${pid}" ]]; then echo "${worker_id}: 无 PID 文件（离线）"; exit 0; fi
  if ! kill -0 "${pid}" 2>/dev/null; then echo "${worker_id}: PID ${pid} 不存在（离线）"; exit 0; fi
  if verify_pid_identity "${pid}" "${RUN_ROOT}/${worker_id}"; then
    echo "${worker_id}: 在线 pid=${pid}"
  else
    echo "${worker_id}: PID ${pid} 存在但身份不匹配（可能残留进程）"; exit 1
  fi
}

pid_check_worker() {
  local worker_id="$1"
  local pid_file="${PIDS_DIR}/${worker_id}.pid"; local pid
  pid="$(cat "${pid_file}" 2>/dev/null || true)"
  if [[ -z "${pid}" ]]; then exit 1; fi
  verify_pid_identity "${pid}" "${RUN_ROOT}/${worker_id}"
}

main() {
  local action="${1:-}"; shift || true
  local worker_id="${1:-}"; shift || true
  if [[ -z "${action}" || -z "${worker_id}" ]]; then usage; exit 2; fi
  if ! is_allowed_worker "${worker_id}"; then echo "非法 workerId: ${worker_id}" >&2; exit 2; fi
  case "${action}" in
    start) launch_worker "${worker_id}" ;;
    stop) stop_worker "${worker_id}" ;;
    pause) pause_worker "${worker_id}" "${1:-5}" ;;
    resume) resume_worker "${worker_id}" ;;
    status) status_worker "${worker_id}" ;;
    pid-check) pid_check_worker "${worker_id}" ;;
    *) echo "非法 action: ${action}" >&2; usage; exit 2 ;;
  esac
}

main "$@"
