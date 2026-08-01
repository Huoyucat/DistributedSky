#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "${PROJECT_DIR}/scripts/process-common.sh"
FIFO="${PROJECT_DIR}/run-live/central/console.fifo"
PID_FILE="${PROJECT_DIR}/run-live/pids/central.pid"
CENTRAL_DIR="${PROJECT_DIR}/run-live/central"

if [[ $# -lt 1 ]]; then
    printf 'Usage: %s <Central console command>\n' "$0" >&2
    exit 2
fi
if [[ ! -p "${FIFO}" ]]; then
    printf 'Central console FIFO is missing: %s\n' "${FIFO}" >&2
    exit 1
fi
pid="$(dsky_read_pid "${PID_FILE}" 2>/dev/null || true)"
if ! dsky_verify_server_pid "${pid}" "${CENTRAL_DIR}"; then
    printf 'Central is not running; command was not queued.\n' >&2
    exit 1
fi
if ! dsky_send_fifo "${FIFO}" "$*" 2; then
    printf 'Timed out sending command to Central; command was not queued.\n' >&2
    exit 1
fi
