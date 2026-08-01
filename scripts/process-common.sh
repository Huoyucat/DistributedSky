#!/usr/bin/env bash

# Shared process/FIFO safety helpers for the LAN demo scripts. This file is
# sourced by other scripts and deliberately does not change shell options.

dsky_read_pid() {
    local file="$1"
    [[ -f "${file}" ]] || return 1
    local pid
    pid="$(<"${file}")"
    [[ "${pid}" =~ ^[0-9]+$ ]] || return 1
    printf '%s\n' "${pid}"
}

dsky_pid_exists() {
    local pid="$1"
    [[ "${pid}" =~ ^[0-9]+$ ]] && kill -0 "${pid}" 2>/dev/null
}

dsky_verify_pid_command() {
    local pid="$1"
    local expected_cwd="$2"
    local marker="$3"
    dsky_pid_exists "${pid}" || return 1

    local cwd wanted cmdline
    cwd="$(readlink -f "/proc/${pid}/cwd" 2>/dev/null || true)"
    wanted="$(readlink -f "${expected_cwd}" 2>/dev/null || true)"
    [[ -n "${cwd}" && -n "${wanted}" && "${cwd}" == "${wanted}" ]] || return 1
    cmdline="$( { tr '\0' ' ' < "/proc/${pid}/cmdline"; } 2>/dev/null || true)"
    [[ "${cmdline}" == *"${marker}"* ]]
}

dsky_verify_server_pid() {
    dsky_verify_pid_command "$1" "$2" KnotServer
}

dsky_clear_pid_file() {
    local file="$1"
    [[ -e "${file}" ]] && : > "${file}"
    return 0
}

dsky_send_fifo() {
    local fifo="$1"
    local command="$2"
    local timeout_seconds="${3:-2}"
    [[ -p "${fifo}" ]] || return 1
    command -v timeout >/dev/null 2>&1 || {
        printf 'Missing required command: timeout\n' >&2
        return 1
    }
    timeout --foreground "${timeout_seconds}s" \
        bash -c 'printf "%s\n" "$2" > "$1"' \
        dsky-fifo-writer "${fifo}" "${command}"
}

dsky_wait_server_exit() {
    local pid="$1"
    local expected_cwd="$2"
    local timeout_seconds="$3"
    local deadline=$((SECONDS + timeout_seconds))
    while dsky_verify_server_pid "${pid}" "${expected_cwd}" \
            && (( SECONDS < deadline )); do
        sleep 0.2
    done
    ! dsky_verify_server_pid "${pid}" "${expected_cwd}"
}

dsky_wait_command_exit() {
    local pid="$1"
    local expected_cwd="$2"
    local marker="$3"
    local timeout_seconds="$4"
    local deadline=$((SECONDS + timeout_seconds))
    while dsky_verify_pid_command "${pid}" "${expected_cwd}" "${marker}" \
            && (( SECONDS < deadline )); do
        sleep 0.2
    done
    ! dsky_verify_pid_command "${pid}" "${expected_cwd}" "${marker}"
}

dsky_stop_keeper() {
    local keeper_file="$1"
    local expected_cwd="$2"
    local keeper
    keeper="$(dsky_read_pid "${keeper_file}" 2>/dev/null || true)"
    if [[ -z "${keeper}" ]]; then
        dsky_clear_pid_file "${keeper_file}"
        return 0
    fi
    if dsky_verify_pid_command "${keeper}" "${expected_cwd}" \
            'tail -f /dev/null'; then
        kill -TERM "${keeper}" 2>/dev/null || true
        dsky_wait_command_exit "${keeper}" "${expected_cwd}" \
            'tail -f /dev/null' 2 || true
    elif dsky_pid_exists "${keeper}"; then
        printf 'Refusing to stop unrelated FIFO keeper PID %s from %s\n' \
            "${keeper}" "${keeper_file}" >&2
        return 1
    fi
    dsky_clear_pid_file "${keeper_file}"
}

dsky_stop_server() {
    local name="$1"
    local expected_cwd="$2"
    local pid_file="$3"
    local fifo="$4"
    local keeper_file="$5"
    local keeper_cwd="$6"
    local graceful_seconds="${7:-30}"
    local term_seconds="${8:-5}"
    local force_kill="${9:-false}"

    local pid
    pid="$(dsky_read_pid "${pid_file}" 2>/dev/null || true)"
    if [[ -z "${pid}" ]]; then
        dsky_stop_keeper "${keeper_file}" "${keeper_cwd}" || true
        dsky_clear_pid_file "${pid_file}"
        printf '%s is not running\n' "${name}"
        return 0
    fi
    if ! dsky_verify_server_pid "${pid}" "${expected_cwd}"; then
        if dsky_pid_exists "${pid}"; then
            printf 'PID %s does not belong to %s; no signal sent\n' \
                "${pid}" "${name}" >&2
            return 1
        fi
        dsky_stop_keeper "${keeper_file}" "${keeper_cwd}" || true
        dsky_clear_pid_file "${pid_file}"
        printf '%s had a stale PID file and is already stopped\n' "${name}"
        return 0
    fi

    local state
    state="$(awk '{print $3}' "/proc/${pid}/stat" 2>/dev/null || true)"
    [[ "${state}" == T ]] && kill -CONT "${pid}" 2>/dev/null || true

    local sent=true
    if ! dsky_send_fifo "${fifo}" stop 2; then
        sent=false
        printf '%s console FIFO unavailable; skipping graceful wait\n' \
            "${name}" >&2
    fi
    if [[ "${sent}" == true ]] \
            && dsky_wait_server_exit "${pid}" "${expected_cwd}" \
                "${graceful_seconds}"; then
        dsky_stop_keeper "${keeper_file}" "${keeper_cwd}" || true
        dsky_clear_pid_file "${pid_file}"
        printf '%s stopped gracefully\n' "${name}"
        return 0
    fi

    if dsky_verify_server_pid "${pid}" "${expected_cwd}"; then
        kill -TERM "${pid}" 2>/dev/null || true
    fi
    if dsky_wait_server_exit "${pid}" "${expected_cwd}" \
            "${term_seconds}"; then
        dsky_stop_keeper "${keeper_file}" "${keeper_cwd}" || true
        dsky_clear_pid_file "${pid_file}"
        printf '%s stopped after SIGTERM\n' "${name}"
        return 0
    fi

    if [[ "${force_kill}" == true ]] \
            && dsky_verify_server_pid "${pid}" "${expected_cwd}"; then
        printf '%s did not stop after SIGTERM; sending SIGKILL\n' \
            "${name}" >&2
        kill -KILL "${pid}" 2>/dev/null || true
        if dsky_wait_server_exit "${pid}" "${expected_cwd}" 5; then
            dsky_stop_keeper "${keeper_file}" "${keeper_cwd}" || true
            dsky_clear_pid_file "${pid_file}"
            printf '%s stopped after SIGKILL\n' "${name}"
            return 0
        fi
    fi

    printf '%s could not be stopped safely\n' "${name}" >&2
    return 1
}

dsky_stop_launcher() {
    local pid_file="$1"
    local expected_cwd="$2"
    local pid
    pid="$(dsky_read_pid "${pid_file}" 2>/dev/null || true)"
    if [[ -z "${pid}" ]]; then
        dsky_clear_pid_file "${pid_file}"
        return 0
    fi
    if ! dsky_verify_pid_command "${pid}" "${expected_cwd}" \
            start-lan-demo.sh; then
        if dsky_pid_exists "${pid}"; then
            printf 'Launcher PID %s belongs to another process; no signal sent\n' \
                "${pid}" >&2
            return 1
        fi
        dsky_clear_pid_file "${pid_file}"
        return 0
    fi
    kill -TERM "${pid}" 2>/dev/null || true
    if ! dsky_wait_command_exit "${pid}" "${expected_cwd}" \
            start-lan-demo.sh 5; then
        kill -KILL "${pid}" 2>/dev/null || true
        dsky_wait_command_exit "${pid}" "${expected_cwd}" \
            start-lan-demo.sh 5 || return 1
    fi
    dsky_clear_pid_file "${pid_file}"
}
