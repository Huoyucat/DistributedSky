#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "${PROJECT_DIR}/scripts/process-common.sh"
RUN_ROOT="${PROJECT_DIR}/run-live"
WORKER_IDS=(worker-a worker-b worker-c)

dsky_stop_launcher "${RUN_ROOT}/pids/start-lan-demo.pid" "${PROJECT_DIR}" || {
    printf 'Could not stop an active LAN demo launcher safely.\n' >&2
    exit 1
}

worker_stop_pids=()
for name in "${WORKER_IDS[@]}"; do
    (
        dsky_stop_server "${name}" "${RUN_ROOT}/${name}" "${RUN_ROOT}/pids/${name}.pid" "${RUN_ROOT}/${name}/console.fifo" "${RUN_ROOT}/pids/${name}-stdin.pid" "${PROJECT_DIR}" 30 5 true
    ) &
    worker_stop_pids+=("$!")
done

failed=false
for stop_pid in "${worker_stop_pids[@]}"; do
    wait "${stop_pid}" || failed=true
done

if [[ "${failed}" == true ]]; then
    printf 'One or more Workers could not be stopped safely; Central remains untouched.\n' >&2
    exit 1
fi

dsky_stop_server central "${RUN_ROOT}/central" "${RUN_ROOT}/pids/central.pid" "${RUN_ROOT}/central/console.fifo" "${RUN_ROOT}/pids/central-stdin.pid" "${PROJECT_DIR}" 30 10 true

printf 'DistributedSky LAN demo stopped. Runtime data remains in %s\n' "${RUN_ROOT}"
