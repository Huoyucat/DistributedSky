#!/usr/bin/env bash
# Opt-in Shard 清理助手。仅在显式 --confirm 时执行；对 FROZEN/FAILED shard
# 真实报错（Central 的 remove 命令只支持 REGISTERED/PAUSED）；绝不删除任何
# 持久化目录与文件，只调用 Central 已支持的 dsky 控制台命令。
#
# 用途：当 demo 因异常进入残留状态时，帮助用户把可移除的 shard 干净
# 撤销，以便 scripts/start-lan-demo.sh 能重新登记。
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
RUN_ROOT="${PROJECT_DIR}/run-live"
CENTRAL_DIR="${RUN_ROOT}/central"
FIFO="${CENTRAL_DIR}/console.fifo"
STATE="${CENTRAL_DIR}/world/data/distributed-sky/central-state.json"

SHARD_IDS=(shard-a shard-b shard-c)
WHITELIST_RE='^(shard-(a|b|c))$'

if [[ "${1:-}" != "--confirm" ]]; then
  cat <<EOF
本脚本仅在显式 --confirm 时执行；不会静默改动任何状态。
对 FROZEN/FAILED 的 shard 会真实报错并退出非零。

  $0 --confirm

读取 Central 状态: ${STATE}
EOF
  exit 2
fi

[[ -f "${STATE}" ]] || { echo "缺少 central-state.json: ${STATE}" >&2; exit 1; }
[[ -p "${FIFO}" ]] || { echo "Central console FIFO 缺失: ${FIFO}（Central 是否运行？）" >&2; exit 1; }

state_of() {
  local shard="$1"
  node -e '
    const s = JSON.parse(require("fs").readFileSync(process.argv[1], "utf8"));
    const rec = (s.shards||[]).find(x => x && x.shard && x.shard.shardId === process.argv[2]);
    process.stdout.write(rec ? (rec.state||"UNKNOWN") : "ABSENT");
  ' "${STATE}" "${shard}"
}

removed=0
blocked=0
for shard in "${SHARD_IDS[@]}"; do
  state="$(state_of "${shard}")"
  case "${state}" in
    REGISTERED|PAUSED)
      printf '移除 %s (state=%s) ... ' "${shard}" "${state}"
      printf 'dsky shard remove %s confirm\n' "${shard}" > "${FIFO}"
      echo "已发送 remove 命令（结果见 Central 日志）"
      removed=$((removed+1))
      ;;
    ABSENT)
      echo "${shard}: 不存在，跳过"
      ;;
    FROZEN|FAILED)
      echo "✗ ${shard} 状态=${state}，Central 的 remove 仅支持 REGISTERED/PAUSED；需 Central 管理介入" >&2
      blocked=$((blocked+1))
      ;;
    LEASED|COMMITTING)
      echo "✗ ${shard} 状态=${state}（运行中）；请先 dsky shard pause 再移除" >&2
      blocked=$((blocked+1))
      ;;
    *)
      echo "✗ ${shard} 未知状态=${state}" >&2
      blocked=$((blocked+1))
      ;;
  esac
done

echo "已移除: ${removed}  被阻塞: ${blocked}"
[[ ${blocked} -eq 0 ]] || exit 1