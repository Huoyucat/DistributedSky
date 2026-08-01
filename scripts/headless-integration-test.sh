#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

if [[ "${DSKY_SKIP_INTEGRATION_BUILD:-false}" != true ]]; then
    DSKY_SKIP_INTEGRATION_BUILD=true "${PROJECT_DIR}/gradlew" -p "${PROJECT_DIR}" \
        :central:build \
        :central:lanTestJar \
        :worker:build \
        :central:writeIntegrationClasspath \
        :worker:writeIntegrationClasspath \
        --console=plain
fi

RUN_ROOT="$(mktemp -d "${PROJECT_DIR}/build/dsky-v3-integration-XXXXXXXX")"
CENTRAL_DIR="${RUN_ROOT}/central"
TLS_DIR="${RUN_ROOT}/tls"
CENTRAL_LOG="${RUN_ROOT}/central-console.log"
CENTRAL_FIFO="${RUN_ROOT}/central.stdin"
PASSWORD="dsky-integration-only"
CENTRAL_GAME_PORT="$(shuf -i 30000-50000 -n 1)"
CENTRAL_PID=""
WORKER_PIDS=()
WORKER_FDS_OPEN=false
WORKER_IDS=(worker-a worker-b worker-c)
SHARD_IDS=(shard-a shard-b shard-c)
MARKER_X=(1 81 161)
FURNACE_X=(2 82 162)

mkdir -p "${CENTRAL_DIR}/config" "${CENTRAL_DIR}/mods" "${TLS_DIR}"
mkfifo "${CENTRAL_FIFO}"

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
    tail -n 160 "${file}" >&2 || true
    return 1
}

wait_for_log_count() {
    local file="$1"
    local pattern="$2"
    local expected_count="$3"
    local timeout_seconds="$4"
    local deadline=$((SECONDS + timeout_seconds))
    while (( SECONDS < deadline )); do
        if [[ -f "${file}" ]] \
            && (( $(grep -Ec -- "${pattern}" "${file}" || true) >= expected_count )); then
            return 0
        fi
        sleep 0.25
    done
    printf 'Timed out waiting for %s occurrences of %s in %s\n' \
        "${expected_count}" "${pattern}" "${file}" >&2
    tail -n 160 "${file}" >&2 || true
    return 1
}

wait_for_state() {
    local jq_expression="$1"
    local timeout_seconds="$2"
    local state_file="${CENTRAL_DIR}/world/data/distributed-sky/central-state.json"
    local deadline=$((SECONDS + timeout_seconds))
    while (( SECONDS < deadline )); do
        if [[ -f "${state_file}" ]] \
            && jq -e "${jq_expression}" "${state_file}" >/dev/null 2>&1; then
            return 0
        fi
        sleep 0.25
    done
    printf 'Timed out waiting for Central state: %s\n' "${jq_expression}" >&2
    [[ -f "${state_file}" ]] && jq . "${state_file}" >&2 || true
    return 1
}

journal_head_file() {
    local shard_id="$1"
    local shard_root="${CENTRAL_DIR}/world/data/distributed-sky/shards/${shard_id}"
    local current_file="${shard_root}/snapshots/CURRENT"
    [[ -f "${current_file}" ]] || return 1
    local current_snapshot
    current_snapshot="$(tr -d '\r\n' < "${current_file}")"
    local snapshot_id="${current_snapshot:21}"
    local head="${shard_root}/delta-journal/${snapshot_id}/HEAD.json"
    [[ -f "${head}" ]] || return 1
    printf '%s\n' "${head}"
}

journal_revision() {
    local head
    head="$(journal_head_file "$1")" || return 1
    jq -r '.durableRevision' "${head}"
}

wait_for_journal_revision() {
    local shard_id="$1"
    local minimum="$2"
    local timeout_seconds="$3"
    local deadline=$((SECONDS + timeout_seconds))
    while (( SECONDS < deadline )); do
        local revision
        revision="$(journal_revision "${shard_id}" 2>/dev/null || true)"
        if [[ "${revision}" =~ ^[0-9]+$ ]] && (( revision >= minimum )); then
            return 0
        fi
        sleep 0.25
    done
    printf 'Timed out waiting for %s durable revision >= %s\n' \
        "${shard_id}" "${minimum}" >&2
    return 1
}

send_central() {
    printf '%s\n' "$1" >&3
}

cleanup() {
    set +e
    if [[ "${WORKER_FDS_OPEN}" == true ]]; then
        printf 'stop\n' >&4 2>/dev/null
        printf 'stop\n' >&5 2>/dev/null
        printf 'stop\n' >&6 2>/dev/null
    fi
    if [[ -n "${CENTRAL_PID}" ]] && kill -0 "${CENTRAL_PID}" 2>/dev/null; then
        printf 'stop\n' >&3 2>/dev/null
    fi
    local deadline=$((SECONDS + 20))
    for pid in "${WORKER_PIDS[@]}" "${CENTRAL_PID}"; do
        [[ -z "${pid}" ]] && continue
        while kill -0 "${pid}" 2>/dev/null && (( SECONDS < deadline )); do
            sleep 0.2
        done
        if kill -0 "${pid}" 2>/dev/null; then
            kill -TERM "${pid}" 2>/dev/null
        fi
    done
    printf 'Integration artifacts retained at %s\n' "${RUN_ROOT}"
}
trap cleanup EXIT

write_server_properties() {
    local directory="$1"
    local worker="$2"
    printf 'eula=true\n' > "${directory}/eula.txt"
    {
        printf 'allow-nether=false\n'
        printf 'difficulty=normal\n'
        printf 'enable-command-block=true\n'
        printf 'enforce-secure-profile=false\n'
        printf 'gamemode=%s\n' "$([[ "${worker}" == true ]] && printf spectator || printf creative)"
        printf 'generate-structures=false\n'
        printf 'level-name=%s\n' "$([[ "${worker}" == true ]] && printf dsky-worker-idle || printf world)"
        if [[ "${worker}" == true ]]; then
            printf 'max-players=1\n'
        else
            printf 'max-players=4\n'
        fi
        printf 'online-mode=false\n'
        printf 'pause-when-empty-seconds=0\n'
        printf 'server-ip=127.0.0.1\n'
        printf 'server-port=%s\n' \
            "$([[ "${worker}" == true ]] \
                && printf 0 || printf '%s' "${CENTRAL_GAME_PORT}")"
        printf 'simulation-distance=2\n'
        printf 'spawn-protection=0\n'
        printf 'sync-chunk-writes=true\n'
        printf 'view-distance=2\n'
    } > "${directory}/server.properties"
}

generate_identity() {
    local id="$1"
    local san="$2"
    local store="${TLS_DIR}/${id}.p12"
    keytool -genkeypair \
        -alias "${id}" \
        -dname "CN=${id}" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 30 \
        -ext "SAN=${san}" \
        -storetype PKCS12 \
        -keystore "${store}" \
        -storepass "${PASSWORD}" \
        -keypass "${PASSWORD}" \
        -noprompt >/dev/null 2>&1
    keytool -exportcert \
        -alias "${id}" \
        -keystore "${store}" \
        -storepass "${PASSWORD}" \
        -rfc \
        -file "${TLS_DIR}/${id}.crt" >/dev/null 2>&1
}

generate_identity central "DNS:localhost,IP:127.0.0.1"
for worker_id in "${WORKER_IDS[@]}"; do
    generate_identity "${worker_id}" "DNS:${worker_id}"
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

write_server_properties "${CENTRAL_DIR}" false
cp "${PROJECT_DIR}/central/build/libs/distributed-sky-lan-test-driver-0.3.0.jar" \
    "${CENTRAL_DIR}/mods/"
cp "${TLS_DIR}/central.p12" "${CENTRAL_DIR}/config/central.p12"
cp "${TLS_DIR}/central-trust.p12" "${CENTRAL_DIR}/config/worker-trust.p12"
{
    printf '{\n'
    printf '  "networkEnabled": true,\n'
    printf '  "listenHost": "127.0.0.1",\n'
    printf '  "listenPort": 25570,\n'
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
    mkdir -p "${worker_dir}/config"
    write_server_properties "${worker_dir}" true
    cp "${TLS_DIR}/${worker_id}.p12" "${worker_dir}/config/worker.p12"
    cp "${TLS_DIR}/worker-trust.p12" "${worker_dir}/config/central-trust.p12"
    {
        printf '{\n'
        printf '  "networkEnabled": true,\n'
        printf '  "workerId": "%s",\n' "${worker_id}"
        printf '  "centralHost": "localhost",\n'
        printf '  "centralPort": 25570,\n'
        printf '  "keyStorePath": "config/worker.p12",\n'
        printf '  "keyStorePasswordEnv": "DSKY_WORKER_KEYSTORE_PASSWORD",\n'
        printf '  "trustStorePath": "config/central-trust.p12",\n'
        printf '  "trustStorePasswordEnv": "DSKY_WORKER_TRUSTSTORE_PASSWORD",\n'
        printf '  "bootstrapWaitSeconds": 180,\n'
        printf '  "autoShutdown": true,\n'
        printf '  "frameTicks": 1,\n'
        printf '  "haloRadius": 2,\n'
        printf '  "disableNether": true,\n'
        printf '  "disableEnd": true,\n'
        printf '  "rejectPlayerLogins": true\n'
        printf '}\n'
    } > "${worker_dir}/config/distributed-sky-worker.json"
    mkfifo "${RUN_ROOT}/${worker_id}.stdin"
done

CENTRAL_CP="$(<"${PROJECT_DIR}/central/build/integration/classpath.txt")"
WORKER_CP="$(<"${PROJECT_DIR}/worker/build/integration/classpath.txt")"
COMMON_JAVA_ARGS=(
    -Xmx768M
    -Dfabric.development=true
    -Dfabric.defaultModDistributionNamespace=official
    -Dfabric.defaultMixinRemapType=static
)

launch_worker() {
    local index="$1"
    local worker_id="${WORKER_IDS[index]}"
    local worker_dir="${RUN_ROOT}/${worker_id}"
    local worker_log="${2:-${RUN_ROOT}/${worker_id}-console.log}"
    local worker_fd=$((4 + index))
    (
        cd "${worker_dir}"
        exec env \
            DSKY_WORKER_KEYSTORE_PASSWORD="${PASSWORD}" \
            DSKY_WORKER_TRUSTSTORE_PASSWORD="${PASSWORD}" \
            java "${COMMON_JAVA_ARGS[@]}" \
            -Dlog4j.configurationFile="${PROJECT_DIR}/.gradle/loom-cache/projects/worker/log4j.xml" \
            -cp "${WORKER_CP}" \
            net.fabricmc.loader.impl.launch.knot.KnotServer nogui <&"${worker_fd}"
    ) > "${worker_log}" 2>&1 &
    WORKER_PIDS[index]=$!
}

launch_central() {
    local central_log="$1"
    (
        cd "${CENTRAL_DIR}"
        exec env \
            DSKY_CENTRAL_KEYSTORE_PASSWORD="${PASSWORD}" \
            DSKY_CENTRAL_TRUSTSTORE_PASSWORD="${PASSWORD}" \
            java "${COMMON_JAVA_ARGS[@]}" \
            -Dlog4j.configurationFile="${PROJECT_DIR}/.gradle/loom-cache/projects/central/log4j.xml" \
            -cp "${CENTRAL_CP}" \
            net.fabricmc.loader.impl.launch.knot.KnotServer nogui <&3
    ) > "${central_log}" 2>&1 &
    CENTRAL_PID=$!
}

exec 3<> "${CENTRAL_FIFO}"
launch_central "${CENTRAL_LOG}"

wait_for_log "${CENTRAL_LOG}" 'Protocol v3 ready:.*network=true' 180
send_central 'setworldspawn 1000 100 1000'

for index in 0 1 2; do
    marker_x="${MARKER_X[index]}"
    furnace_x="${FURNACE_X[index]}"
    send_central "forceload add ${marker_x} 1 ${furnace_x} 2"
    send_central "fill ${marker_x} 99 0 $((marker_x + 3)) 104 3 minecraft:air"
    send_central "setblock ${marker_x} 100 1 minecraft:bedrock"
    send_central "setblock ${furnace_x} 100 2 minecraft:furnace"
    send_central "item replace block ${furnace_x} 100 2 container.0 with minecraft:raw_iron 2"
    send_central "item replace block ${furnace_x} 100 2 container.1 with minecraft:coal 1"
    send_central 'save-all flush'
    send_central "forceload remove ${marker_x} 1 ${furnace_x} 2"
    send_central "dsky shard registerAt ${SHARD_IDS[index]} ${WORKER_IDS[index]} ${marker_x} 100 1"
    wait_for_log "${CENTRAL_LOG}" "已登记 ${SHARD_IDS[index]}" 120
done

exec 4<> "${RUN_ROOT}/worker-a.stdin"
exec 5<> "${RUN_ROOT}/worker-b.stdin"
exec 6<> "${RUN_ROOT}/worker-c.stdin"
WORKER_FDS_OPEN=true
for index in 0 1 2; do
    launch_worker "${index}"
done

for worker_id in "${WORKER_IDS[@]}"; do
    wait_for_log "${CENTRAL_LOG}" \
        "Worker ${worker_id} connected with verified mTLS identity" 180
done

for shard_id in "${SHARD_IDS[@]}"; do
    send_central "dsky shard start ${shard_id}"
done

for index in 0 1 2; do
    wait_for_log "${RUN_ROOT}/${WORKER_IDS[index]}-console.log" \
        'Submitted frame .* exactly 1 ticks' 240
done
for shard_id in "${SHARD_IDS[@]}"; do
    wait_for_journal_revision "${shard_id}" 2 60
done

# A test-only server plugin now drives the exact unmodified 26.2 wire
# protocol over TCP. It logs in without a client mod, places through Worker-A,
# receives Central's vanilla mirror update, then the console invokes the same
# /island visit command a real player would use and it repeats on Worker-B.
send_central "dskylan connect ${CENTRAL_GAME_PORT}"
wait_for_log "${CENTRAL_LOG}" \
    'DSKY_LAN_STAGE_A Worker placement mirrored' 120
send_central 'execute as DskyLan run island visit shard-b'
wait_for_log "${CENTRAL_LOG}" \
    'DSKY_LAN_SUCCESS original protocol login' 120
wait_for_log "${CENTRAL_LOG}" \
    'Released player .* from shard shard-b' 120

send_central "dskylan connect3 ${CENTRAL_GAME_PORT}"
wait_for_log "${CENTRAL_LOG}" \
    'DSKY_LAN_THREE_CLIENTS_SUCCESS three occupied shards and fourth rejected' 120
wait_for_log_count "${CENTRAL_LOG}" \
    'Released player .* from shard' 4 120

shard_a_before_kill="$(journal_revision shard-a)"
shard_c_before_kill="$(journal_revision shard-c)"

# Prove fixed assignment and fencing: killing B must not stop A/C. Central
# waits for B's lease to expire, increments its fence, and never gives it to
# another Worker. The same workerId then reconnects from a fresh Snapshot.
worker_b_pid="${WORKER_PIDS[1]}"
kill -KILL "${worker_b_pid}"
wait "${worker_b_pid}" 2>/dev/null || true
WORKER_PIDS[1]=""
wait_for_log "${CENTRAL_LOG}" 'Worker worker-b disconnected' 60
wait_for_journal_revision shard-a "$((shard_a_before_kill + 1))" 30
wait_for_journal_revision shard-c "$((shard_c_before_kill + 1))" 30
send_central 'dsky shard pause shard-a'
send_central 'dsky shard pause shard-c'
wait_for_state '
    ([.shards[] | select(.shard.shardId == "shard-b")][0]
        | .state == "FROZEN" and .fenceEpoch >= 2)
    and ([.shards[] | select(
        (.shard.shardId == "shard-a" or .shard.shardId == "shard-c")
        and .state == "PAUSED"
        and .stateRevision >= 3)] | length == 2)
' 90

WORKER_B_RESTART_LOG="${RUN_ROOT}/worker-b-restart-console.log"
launch_worker 1 "${WORKER_B_RESTART_LOG}"
wait_for_log_count "${CENTRAL_LOG}" \
    'Worker worker-b connected with verified mTLS identity' 2 180
send_central 'dsky shard resume shard-b'
wait_for_log "${WORKER_B_RESTART_LOG}" \
        'Submitted frame .* exactly 1 ticks' 240
wait_for_state '
    [.shards[] | select(
        .shard.shardId == "shard-b"
        and .stateRevision >= 3
        and .fenceEpoch >= 2)] | length == 1
' 180

send_central 'dsky shard pause shard-b'
wait_for_state '[.shards[] | select(.state == "PAUSED")] | length == 3' 180

for index in 0 1 2; do
    furnace_x="${FURNACE_X[index]}"
    send_central "forceload add ${furnace_x} 2"
    send_central "data get block ${furnace_x} 100 2"
    send_central "forceload remove ${furnace_x} 2"
done
wait_for_log "${CENTRAL_LOG}" 'raw_iron' 60

STATE_FILE="${CENTRAL_DIR}/world/data/distributed-sky/central-state.json"
jq -e '
.protocolVersion == 3
    and (.shards | length == 3)
    and ([.shards[].shard.workerId] | unique | length == 3)
    and ([.shards[].committedTick >= 1] | all)
    and ([.shards[].stateRevision >= 2] | all)
    and ([.shards[].state == "PAUSED"] | all)
    and ([.shards[] | select(
        .shard.shardId == "shard-b" and .fenceEpoch >= 2)] | length == 1)
' "${STATE_FILE}" >/dev/null

for index in 0 1 2; do
    shard_id="${SHARD_IDS[index]}"
    worker_id="${WORKER_IDS[index]}"
    snapshot_root="${CENTRAL_DIR}/world/data/distributed-sky/shards/${shard_id}/snapshots"
    journal_root="${CENTRAL_DIR}/world/data/distributed-sky/shards/${shard_id}/delta-journal"
    [[ -f "${snapshot_root}/CURRENT" ]]
    current_snapshot="$(tr -d '\r\n' < "${snapshot_root}/CURRENT")"
    current_snapshot_id="${current_snapshot:21}"
    head_file="${journal_root}/${current_snapshot_id}/HEAD.json"
    [[ -f "${head_file}" ]]
    state_revision="$(jq -r \
        --arg shardId "${shard_id}" \
        '.shards[] | select(.shard.shardId == $shardId) | .stateRevision' \
        "${STATE_FILE}")"
    state_tick="$(jq -r \
        --arg shardId "${shard_id}" \
        '.shards[] | select(.shard.shardId == $shardId) | .committedTick' \
        "${STATE_FILE}")"
    jq -e \
        --arg shardId "${shard_id}" \
        --argjson revision "${state_revision}" \
        --argjson tick "${state_tick}" '
            .protocolVersion == 3
            and .shardId == $shardId
            and .durableRevision == $revision
            and .durableTick == $tick
            and .batchCount >= 1
            and .journalBytes > 0
        ' "${head_file}" >/dev/null
    mapfile -t manifests < <(find "$(dirname "${head_file}")/batches" \
        -mindepth 2 -maxdepth 2 -name manifest.json -type f -print | sort)
    (( ${#manifests[@]} >= 1 ))
    for manifest in "${manifests[@]}"; do
        jq -e \
            --arg shardId "${shard_id}" \
            '
                .protocolVersion == 3
                and .shardId == $shardId
                and (.frames | length) >= 1
                and (.frames | length) <= 10
                and .endRevision == (.baseRevision + (.frames | length))
                and .endTick == (.startTick + (.frames | length))
            ' "${manifest}" >/dev/null
    done
    mapfile -t results < <(find "$(dirname "${head_file}")/batches" \
        -type f -path '*/frames/*/result.json' -print | sort)
    (( ${#results[@]} >= 1 ))
    for result in "${results[@]}"; do
        jq -e \
            --arg shardId "${shard_id}" \
            --arg workerId "${worker_id}" '
                .shardId == $shardId
                and .workerId == $workerId
                and (.tickRange.toExclusive - .tickRange.fromInclusive == 1)
                and .haloBeforeHash == .haloAfterHash
                and .success == true
            ' "${result}" >/dev/null
    done
    jq -s -e '
        any(.[].components[];
            .key.kind == "CHUNK" and .beforeHash != .afterHash)
    ' "${results[@]}" >/dev/null
done

cp "${STATE_FILE}" "${RUN_ROOT}/state-before-journal-replay.json"
send_central 'stop'
wait "${CENTRAL_PID}"
CENTRAL_PID=""
for fd in 4 5 6; do
    printf 'stop\n' >&"${fd}" 2>/dev/null || true
done
for pid in "${WORKER_PIDS[@]}"; do
    wait "${pid}" || true
done
WORKER_PIDS=()

# Restart Central without Workers. It must rebuild every owned component from
# the current Snapshot plus the hash-linked durable Journal and preserve the
# exact paused revision/tick/frame head.
RECOVERY_LOG="${RUN_ROOT}/central-journal-recovery-console.log"
launch_central "${RECOVERY_LOG}"
wait_for_log "${RECOVERY_LOG}" 'Recovered shard shard-a to durable revision' 180
wait_for_log "${RECOVERY_LOG}" 'Recovered shard shard-b to durable revision' 180
wait_for_log "${RECOVERY_LOG}" 'Recovered shard shard-c to durable revision' 180
wait_for_log "${RECOVERY_LOG}" 'Protocol v3 ready:' 180
jq -s -e '
    (.[0].shards | map({
        id: .shard.shardId,
        revision: .stateRevision,
        tick: .committedTick,
        head: .headFrameHash,
        state: .state
    }) | sort_by(.id))
    ==
    (.[1].shards | map({
        id: .shard.shardId,
        revision: .stateRevision,
        tick: .committedTick,
        head: .headFrameHash,
        state: .state
    }) | sort_by(.id))
' "${RUN_ROOT}/state-before-journal-replay.json" "${STATE_FILE}" >/dev/null
send_central 'stop'
wait "${CENTRAL_PID}"
CENTRAL_PID=""

jq -n \
    --arg runRoot "${RUN_ROOT}" \
    --argjson shardCount 3 \
    --argjson frameTicks 1 \
    '{
        success: true,
        protocolVersion: 3,
        shards: $shardCount,
        frameTicks: $frameTicks,
        mtls: true,
        workerBRecovery: true,
        deltaJournal: true,
        journalReplay: true,
        artifacts: $runRoot
    }' > "${RUN_ROOT}/result.json"

printf 'DistributedSky v3 headless integration passed: 3 shards, mTLS, fencing, durable Journal replay, 1 tick/frame\n'
