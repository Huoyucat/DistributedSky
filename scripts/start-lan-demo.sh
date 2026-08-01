#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "${PROJECT_DIR}/scripts/process-common.sh"
RUN_ROOT="${PROJECT_DIR}/run-live"
CENTRAL_DIR="${RUN_ROOT}/central"
TLS_DIR="${RUN_ROOT}/secrets/tls"
PASSWORD_FILE="${RUN_ROOT}/secrets/tls-password"
STARTER_PID_FILE="${RUN_ROOT}/pids/start-lan-demo.pid"
GAME_PORT=25540
MTLS_PORT=25541
WORKER_IDS=(worker-a worker-b worker-c)
SHARD_IDS=(shard-a shard-b shard-c)
MARKER_X=(1 81 161)
START_COMPLETED=false
LAUNCHED_NAMES=()

detect_lan_ip() {
    ip -4 route get 1.1.1.1 2>/dev/null \
        | awk '{for (i=1; i<=NF; i++) if ($i == "src") {print $(i+1); exit}}'
}

LAN_IP="${DSKY_LAN_IP:-$(detect_lan_ip)}"
if [[ ! "${LAN_IP}" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]]; then
    LAN_IP=127.0.0.1
fi

mkdir -p "${RUN_ROOT}/pids"
existing_starter="$(dsky_read_pid "${STARTER_PID_FILE}" 2>/dev/null || true)"
if [[ -n "${existing_starter}" ]]; then
    if dsky_verify_pid_command "${existing_starter}" "${PROJECT_DIR}" start-lan-demo.sh; then
        printf 'DistributedSky LAN demo startup is already running (pid %s).\n' "${existing_starter}" >&2
        exit 1
    elif dsky_pid_exists "${existing_starter}"; then
        printf 'Refusing to overwrite unrelated launcher PID %s.\n' "${existing_starter}" >&2
        exit 1
    fi
fi
printf '%s\n' "$$" > "${STARTER_PID_FILE}"

cleanup_start() {
    local status=$?
    local recorded
    recorded="$(dsky_read_pid "${STARTER_PID_FILE}" 2>/dev/null || true)"
    [[ "${recorded}" == "$$" ]] && dsky_clear_pid_file "${STARTER_PID_FILE}"
    if (( status != 0 )) && [[ "${START_COMPLETED}" != true ]]; then
        printf 'LAN demo startup failed; rolling back partial processes.\n' >&2
        local index name directory
        for ((index=${#LAUNCHED_NAMES[@]} - 1; index >= 0; index--)); do
            name="${LAUNCHED_NAMES[index]}"
            directory="${RUN_ROOT}/${name}"
            [[ "${name}" == central ]] && directory="${CENTRAL_DIR}"
            dsky_stop_server "${name}" "${directory}" "${RUN_ROOT}/pids/${name}.pid" "${directory}/console.fifo" "${RUN_ROOT}/pids/${name}-stdin.pid" "${PROJECT_DIR}" 5 5 true || true
        done
    fi
    return "${status}"
}
trap cleanup_start EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

port_is_listening() {
    ss -ltnH | awk -v suffix=":$1" '$4 ~ suffix "$" {found=1} END {exit !found}'
}

require_free_port() {
    local port="$1"
    if port_is_listening "${port}"; then
        printf 'Refusing to start: TCP port %s is already in use.\n' "${port}" >&2
        ss -ltnpH | awk -v suffix=":${port}" '$4 ~ suffix "$" {print}' >&2 || true
        exit 1
    fi
}

pid_is_live() {
    local file="$1"
    local expected_cwd="$2"
    local pid
    pid="$(dsky_read_pid "${file}" 2>/dev/null || true)"
    [[ -n "${pid}" ]] && dsky_verify_server_pid "${pid}" "${expected_cwd}"
}

wait_for_log() {
    local file="$1"
    local pattern="$2"
    local timeout_seconds="$3"
    local deadline=$((SECONDS + timeout_seconds))
    while (( SECONDS < deadline )); do
        if [[ -f "${file}" ]] && grep -Eq -- "${pattern}" "${file}"; then
            return 0
        fi
        sleep 0.25
    done
    printf 'Timed out waiting for %s in %s\n' "${pattern}" "${file}" >&2
    tail -n 120 "${file}" >&2 || true
    return 1
}

send_console() {
    local central_pid
    central_pid="$(dsky_read_pid "${RUN_ROOT}/pids/central.pid" 2>/dev/null || true)"
    dsky_verify_server_pid "${central_pid}" "${CENTRAL_DIR}" || {
        printf 'Central is not running; command not sent: %s\n' "$1" >&2
        return 1
    }
    dsky_send_fifo "${CENTRAL_DIR}/console.fifo" "$1" 2 || {
        printf 'Timed out sending Central command: %s\n' "$1" >&2
        return 1
    }
}

write_server_properties() {
    local directory="$1"
    local worker="$2"
    printf 'eula=true\n' > "${directory}/eula.txt"
    {
        printf 'allow-flight=true\n'
        printf 'allow-nether=false\n'
        printf 'difficulty=normal\n'
        printf 'enable-command-block=true\n'
        printf 'enforce-secure-profile=false\n'
        printf 'gamemode=%s\n' "$([[ "${worker}" == true ]] && printf spectator || printf creative)"
        printf 'generate-structures=false\n'
        if [[ "${worker}" == true ]]; then
            printf 'level-name=dsky-worker-idle\n'
            printf 'level-type=minecraft:normal\n'
            printf 'max-players=1\n'
            printf 'server-ip=127.0.0.1\n'
            printf 'server-port=0\n'
        else
            printf 'generator-settings={"biome":"minecraft:the_void","layers":[{"block":"minecraft:air","height":1}]}\n'
            printf 'level-name=world\n'
            printf 'level-type=minecraft:flat\n'
            printf 'max-players=4\n'
            printf 'motd=DistributedSky LAN Demo\n'
            printf 'server-ip=0.0.0.0\n'
            printf 'server-port=%s\n' "${GAME_PORT}"
        fi
        printf 'online-mode=false\n'
        printf 'pause-when-empty-seconds=0\n'
        printf 'simulation-distance=2\n'
        printf 'spawn-protection=0\n'
        printf 'sync-chunk-writes=true\n'
        printf 'view-distance=2\n'
    } > "${directory}/server.properties"
}

generate_identity() {
    local id="$1"
    local san="$2"
    local password="$3"
    keytool -genkeypair \
        -alias "${id}" \
        -dname "CN=${id}" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 3650 \
        -ext "SAN=${san}" \
        -storetype PKCS12 \
        -keystore "${TLS_DIR}/${id}.p12" \
        -storepass "${password}" \
        -keypass "${password}" \
        -noprompt >/dev/null 2>&1
    keytool -exportcert \
        -alias "${id}" \
        -keystore "${TLS_DIR}/${id}.p12" \
        -storepass "${password}" \
        -rfc \
        -file "${TLS_DIR}/${id}.crt" >/dev/null 2>&1
}

launch_with_fifo() {
    local name="$1"
    local directory="$2"
    local classpath="$3"
    local log4j="$4"
    local password="$5"
    local fifo="${directory}/console.fifo"
    local log="${RUN_ROOT}/logs/${name}.log"
    local pid_file="${RUN_ROOT}/pids/${name}.pid"
    local keeper_file="${RUN_ROOT}/pids/${name}-stdin.pid"

    local existing_pid
    existing_pid="$(dsky_read_pid "${pid_file}" 2>/dev/null || true)"
    if [[ -n "${existing_pid}" ]]; then
        if dsky_verify_server_pid "${existing_pid}" "${directory}"; then
            printf '%s is already running (pid %s).\n' "${name}" "${existing_pid}" >&2
            return 1
        elif dsky_pid_exists "${existing_pid}"; then
            printf 'PID %s does not belong to %s; refusing to overwrite it.\n' "${existing_pid}" "${name}" >&2
            return 1
        fi
        dsky_clear_pid_file "${pid_file}"
    fi
    dsky_stop_keeper "${keeper_file}" "${PROJECT_DIR}" || return 1
    [[ -p "${fifo}" ]] || mkfifo "${fifo}"
    setsid tail -f /dev/null > "${fifo}" 2>/dev/null &
    printf '%s\n' "$!" > "${keeper_file}"

    if [[ "${name}" == central ]]; then
        (
            cd "${directory}"
            exec setsid env \
                DSKY_CENTRAL_KEYSTORE_PASSWORD="${password}" \
                DSKY_CENTRAL_TRUSTSTORE_PASSWORD="${password}" \
                java -Xms512M -Xmx2G \
                -Dfabric.development=true \
                -Dfabric.defaultModDistributionNamespace=official \
                -Dfabric.defaultMixinRemapType=static \
                -Dlog4j.configurationFile="${log4j}" \
                -cp "${classpath}" \
                net.fabricmc.loader.impl.launch.knot.KnotServer nogui
        ) < "${fifo}" > "${log}" 2>&1 &
    else
        (
            cd "${directory}"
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
        ) < "${fifo}" > "${log}" 2>&1 &
    fi
    printf '%s\n' "$!" > "${pid_file}"
    LAUNCHED_NAMES+=("${name}")
}

if pid_is_live "${RUN_ROOT}/pids/central.pid" "${CENTRAL_DIR}"; then
    all_workers_live=true
    for worker_id in "${WORKER_IDS[@]}"; do
        if ! pid_is_live "${RUN_ROOT}/pids/${worker_id}.pid" "${RUN_ROOT}/${worker_id}"; then
            all_workers_live=false
        fi
    done
    if [[ "${all_workers_live}" == true ]]; then
        START_COMPLETED=true
        printf 'DistributedSky LAN demo is already running.\n'
        printf 'Connect with vanilla Minecraft 26.2: %s:%s\n' "${LAN_IP}" "${GAME_PORT}"
        exit 0
    fi
    printf 'Central is running but one or more Workers are missing; use the stop script before a full restart.\n' >&2
    exit 1
fi

require_free_port "${GAME_PORT}"
require_free_port "${MTLS_PORT}"

cd "${PROJECT_DIR}"
./gradlew \
    :central:jar :worker:jar \
    :central:writeIntegrationClasspath \
    :worker:writeIntegrationClasspath \
    --console=plain

mkdir -p \
    "${CENTRAL_DIR}/config" \
    "${CENTRAL_DIR}/mods" \
    "${TLS_DIR}" \
    "${RUN_ROOT}/logs" \
    "${RUN_ROOT}/pids"

if [[ ! -f "${PASSWORD_FILE}" ]]; then
    umask 077
    openssl rand -hex 24 > "${PASSWORD_FILE}"
fi
chmod 600 "${PASSWORD_FILE}"
PASSWORD="$(<"${PASSWORD_FILE}")"

if [[ ! -f "${TLS_DIR}/central.p12" ]]; then
    generate_identity central "DNS:localhost,IP:127.0.0.1,IP:${LAN_IP}" "${PASSWORD}"
    for worker_id in "${WORKER_IDS[@]}"; do
        generate_identity "${worker_id}" "DNS:${worker_id}" "${PASSWORD}"
    done
    for worker_id in "${WORKER_IDS[@]}"; do
        keytool -importcert \
            -alias "${worker_id}" \
            -file "${TLS_DIR}/${worker_id}.crt" \
            -keystore "${TLS_DIR}/central-trust.p12" \
            -storetype PKCS12 \
            -storepass "${PASSWORD}" \
            -noprompt >/dev/null 2>&1
    done
    keytool -importcert \
        -alias central \
        -file "${TLS_DIR}/central.crt" \
        -keystore "${TLS_DIR}/worker-trust.p12" \
        -storetype PKCS12 \
        -storepass "${PASSWORD}" \
        -noprompt >/dev/null 2>&1
fi

write_server_properties "${CENTRAL_DIR}" false
cp "${TLS_DIR}/central.p12" "${CENTRAL_DIR}/config/central.p12"
cp "${TLS_DIR}/central-trust.p12" "${CENTRAL_DIR}/config/worker-trust.p12"
{
    printf '{\n'
    printf '  "networkEnabled": true,\n'
    printf '  "listenHost": "127.0.0.1",\n'
    printf '  "listenPort": %s,\n' "${MTLS_PORT}"
    printf '  "keyStorePath": "config/central.p12",\n'
    printf '  "keyStorePasswordEnv": "DSKY_CENTRAL_KEYSTORE_PASSWORD",\n'
    printf '  "trustStorePath": "config/worker-trust.p12",\n'
    printf '  "trustStorePasswordEnv": "DSKY_CENTRAL_TRUSTSTORE_PASSWORD",\n'
    printf '  "frameTicks": 1,\n'
    printf '  "haloRadius": 2,\n'
    printf '  "leaseTtlSeconds": 30,\n'
    printf '  "heartbeatSeconds": 5,\n'
    printf '  "leaseRenewSeconds": 10,\n'
    printf '  "leaseStartGuardSeconds": 10,\n'
    printf '  "snapshotEveryFrames": 12000,\n'
    printf '  "snapshotMaxDeltaBytes": 67108864,\n'
    printf '  "blockPlayersFromFrozenHalo": true,\n'
    printf '  "createWriteAheadLogs": true\n'
    printf '}\n'
} > "${CENTRAL_DIR}/config/distributed-sky-central.json"

for index in 0 1 2; do
    worker_id="${WORKER_IDS[index]}"
    worker_dir="${RUN_ROOT}/${worker_id}"
    mkdir -p "${worker_dir}/config" "${worker_dir}/mods"
    write_server_properties "${worker_dir}" true
    cp "${TLS_DIR}/${worker_id}.p12" "${worker_dir}/config/worker.p12"
    cp "${TLS_DIR}/worker-trust.p12" "${worker_dir}/config/central-trust.p12"
    {
        printf '{\n'
        printf '  "networkEnabled": true,\n'
        printf '  "workerId": "%s",\n' "${worker_id}"
        printf '  "centralHost": "localhost",\n'
        printf '  "centralPort": %s,\n' "${MTLS_PORT}"
        printf '  "keyStorePath": "config/worker.p12",\n'
        printf '  "keyStorePasswordEnv": "DSKY_WORKER_KEYSTORE_PASSWORD",\n'
        printf '  "trustStorePath": "config/central-trust.p12",\n'
        printf '  "trustStorePasswordEnv": "DSKY_WORKER_TRUSTSTORE_PASSWORD",\n'
        printf '  "bootstrapWaitSeconds": 180,\n'
        printf '  "autoShutdown": false,\n'
        printf '  "frameTicks": 1,\n'
        printf '  "haloRadius": 2,\n'
        printf '  "disableNether": true,\n'
        printf '  "disableEnd": true,\n'
        printf '  "rejectPlayerLogins": true\n'
        printf '}\n'
    } > "${worker_dir}/config/distributed-sky-worker.json"
done

CENTRAL_CP="$(<"${PROJECT_DIR}/central/build/integration/classpath.txt")"
WORKER_CP="$(<"${PROJECT_DIR}/worker/build/integration/classpath.txt")"
CENTRAL_LOG4J="${PROJECT_DIR}/.gradle/loom-cache/projects/central/log4j.xml"
WORKER_LOG4J="${PROJECT_DIR}/.gradle/loom-cache/projects/worker/log4j.xml"

launch_with_fifo central "${CENTRAL_DIR}" "${CENTRAL_CP}" "${CENTRAL_LOG4J}" "${PASSWORD}"
wait_for_log "${RUN_ROOT}/logs/central.log" 'Protocol v3 ready:.*network=true' 180

if [[ ! -f "${RUN_ROOT}/INITIALIZED" ]]; then
    send_console 'setworldspawn 1000 100 1000'
    for index in 0 1 2; do
        marker_x="${MARKER_X[index]}"
        send_console "forceload add ${marker_x} 1 ${marker_x} 1"
        send_console "setblock ${marker_x} 100 1 minecraft:bedrock"
        send_console 'save-all flush'
        send_console "forceload remove ${marker_x} 1 ${marker_x} 1"
        send_console "dsky shard registerAt ${SHARD_IDS[index]} ${WORKER_IDS[index]} ${marker_x} 100 1"
        wait_for_log "${RUN_ROOT}/logs/central.log" "已登记 ${SHARD_IDS[index]}" 120
    done
    touch "${RUN_ROOT}/INITIALIZED"
fi

for index in 0 1 2; do
    worker_id="${WORKER_IDS[index]}"
    launch_with_fifo \
        "${worker_id}" \
        "${RUN_ROOT}/${worker_id}" \
        "${WORKER_CP}" \
        "${WORKER_LOG4J}" \
        "${PASSWORD}"
done

for worker_id in "${WORKER_IDS[@]}"; do
    wait_for_log "${RUN_ROOT}/logs/central.log" \
        "Worker ${worker_id} connected with verified mTLS identity" 180
done

STATE_FILE="${CENTRAL_DIR}/world/data/distributed-sky/central-state.json"
ACTIVE_WORKERS=()
DEGRADED_SHARDS=()
for index in 0 1 2; do
    shard_id="${SHARD_IDS[index]}"
    worker_id="${WORKER_IDS[index]}"
    shard_state="$(jq -r --arg shard_id "${shard_id}" \
        '.shards[] | select(.shard.shardId == $shard_id) | .state' \
        "${STATE_FILE}")"
    case "${shard_state}" in
        REGISTERED|FROZEN|PAUSED)
            send_console "dsky shard start ${shard_id}"
            ACTIVE_WORKERS+=("${worker_id}")
            ;;
        LEASED)
            ACTIVE_WORKERS+=("${worker_id}")
            ;;
        FAILED|COMMITTING)
            DEGRADED_SHARDS+=("${shard_id}:${shard_state}")
            ;;
        *)
            printf 'Unknown or missing state for %s: %s\n' \
                "${shard_id}" "${shard_state:-<missing>}" >&2
            exit 1
            ;;
    esac
done
touch "${RUN_ROOT}/STARTED_ONCE"

for worker_id in "${ACTIVE_WORKERS[@]}"; do
    wait_for_log "${RUN_ROOT}/logs/${worker_id}.log" \
        'Submitted frame .* exactly 1 ticks' 240
done

START_COMPLETED=true
printf '\nDistributedSky LAN demo is ready.\n'
printf 'Vanilla Minecraft version: 26.2\n'
printf 'Connect address: %s:%s\n' "${LAN_IP}" "${GAME_PORT}"
printf 'Central log: %s\n' "${RUN_ROOT}/logs/central.log"
printf 'Console command: scripts/lan-console.sh <command>\n'
printf 'Stop command: scripts/stop-lan-demo.sh\n'
if (( ${#DEGRADED_SHARDS[@]} > 0 )); then
    printf 'Degraded shards preserved for manual recovery: %s\n' \
        "${DEGRADED_SHARDS[*]}"
fi
