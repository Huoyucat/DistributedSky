package io.github.huoyucat.distributedsky.common;

import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class FrameValidator {
    private FrameValidator() {
    }

    public static ValidatedFrame validate(
            ShardStateRecord state,
            LeaseGrant lease,
            TickFrameRequest request,
            TickFrameResult result,
            List<byte[]> payloads,
            Map<ComponentKey, String> currentHashes,
            Instant now
    ) throws ProtocolException {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(payloads, "payloads");
        Objects.requireNonNull(currentHashes, "currentHashes");
        Objects.requireNonNull(now, "now");

        if (state.state() != ShardLifecycleState.LEASED) {
            throw new ProtocolException("Shard is not LEASED");
        }
        if (!lease.isValidAt(now)) {
            throw new ProtocolException("Lease expired before frame commit");
        }
        requireIdentity(state, lease, request, result);
        request.tickRange().requireFrameLength();
        if (request.baseRevision() != state.stateRevision()
                || result.baseRevision() != state.stateRevision()) {
            throw new ProtocolException("Stale baseRevision");
        }
        if (request.tickRange().fromInclusive() != state.committedTick()
                || !result.tickRange().equals(request.tickRange())) {
            throw new ProtocolException("Non-contiguous or mismatched tickRange");
        }
        if (!state.headFrameHash().equals(request.previousFrameHash())
                || !state.headFrameHash().equals(result.previousFrameHash())) {
            throw new ProtocolException("Broken previousFrameHash chain");
        }
        if (!request.haloHash().equals(result.haloBeforeHash())
                || !result.haloBeforeHash().equals(result.haloAfterHash())) {
            throw new ProtocolException("Worker attempted to mutate the read-only halo");
        }
        if (!ProtocolHashes.requestHash(request).equals(request.requestHash())
                || !request.requestHash().equals(result.requestHash())) {
            throw new ProtocolException("TickFrame request hash mismatch");
        }
        if (!ProtocolHashes.frameHash(result).equals(result.frameHash())) {
            throw new ProtocolException("TickFrame result hash mismatch");
        }
        if (!result.success()) {
            throw new ProtocolException("Worker returned an unsuccessful frame");
        }
        validatePlayerFields(state, request, result, payloads);

        EnumSet<ComponentKind> represented = EnumSet.noneOf(ComponentKind.class);
        Map<ComponentKey, String> nextHashes = new HashMap<>(currentHashes);
        long payloadBytes = 0;
        for (ComponentDelta component : result.components()) {
            ComponentKey key = component.key();
            if (!state.shard().owns(key.chunk().x(), key.chunk().z())) {
                throw new ProtocolException("Delta targets a non-owned chunk: " + key);
            }
            if (!represented.add(key.kind())) {
                throw new ProtocolException("Duplicate component kind: " + key.kind());
            }
            String current = currentHashes.get(key);
            if (current == null || !current.equals(component.beforeHash())) {
                throw new ProtocolException("Component beforeHash mismatch for " + key);
            }
            if (component.changed() && !component.absentAfter()) {
                int index = component.payloadIndex();
                if (index < 0 || index >= payloads.size()) {
                    throw new ProtocolException("Missing payload for " + key);
                }
                byte[] payload = payloads.get(index);
                if (payload.length != component.payloadLength()
                        || !SnapshotHash.sha256(payload).equals(component.payloadHash())) {
                    throw new ProtocolException("Payload length/hash mismatch for " + key);
                }
                payloadBytes = Math.addExact(payloadBytes, payload.length);
            }
            nextHashes.put(key, component.afterHash());
        }
        if (represented.size() != ComponentKind.values().length) {
            throw new ProtocolException("Frame omitted an owned component");
        }
        return new ValidatedFrame(Map.copyOf(nextHashes), payloadBytes);
    }

    private static void requireIdentity(
            ShardStateRecord state,
            LeaseGrant lease,
            TickFrameRequest request,
            TickFrameResult result
    ) throws ProtocolException {
        ShardDefinition shard = state.shard();
        if (!shard.worldId().equals(lease.worldId())
                || !shard.worldId().equals(request.worldId())
                || !shard.worldId().equals(result.worldId())
                || !shard.shardId().equals(lease.shardId())
                || !shard.shardId().equals(request.shardId())
                || !shard.shardId().equals(result.shardId())
                || !shard.workerId().equals(lease.workerId())
                || !shard.workerId().equals(request.workerId())
                || !shard.workerId().equals(result.workerId())) {
            throw new ProtocolException("worldId/shardId/workerId mismatch");
        }
        if (!lease.leaseId().equals(state.activeLeaseId())
                || !lease.leaseId().equals(request.leaseId())
                || !lease.leaseId().equals(result.leaseId())
                || lease.fenceEpoch() != state.fenceEpoch()
                || lease.fenceEpoch() != request.fenceEpoch()
                || lease.fenceEpoch() != result.fenceEpoch()) {
            throw new ProtocolException("Lease or fencing token mismatch");
        }
        if (!request.requestId().equals(result.requestId())) {
            throw new ProtocolException("requestId mismatch");
        }
    }

    public record ValidatedFrame(Map<ComponentKey, String> nextHashes, long payloadBytes) {
        public ValidatedFrame {
            nextHashes = Map.copyOf(nextHashes);
        }
    }

    /**
     * 阶段 A only enforces the absent/absent invariant: when the request carries
     * no visit player, the result must carry no PlayerStateDelta/ClientEffectBatch.
     * Full v3 player authority equality (ownership epoch, hash chain, applied
     * seqs containment, payload integrity) is added when visit players exist.
     */
    private static void validatePlayerFields(
            ShardStateRecord state,
            TickFrameRequest request,
            TickFrameResult result,
            List<byte[]> payloads
    ) throws ProtocolException {
        if (request.playerIdentity() == null) {
            if (result.playerStateDelta() != null || result.clientEffects() != null) {
                throw new ProtocolException(
                        "无人 TickFrame carries player state without a player identity");
            }
            if (!request.inputs().isEmpty()) {
                throw new ProtocolException(
                        "无人 TickFrame carries player inputs without a player identity");
            }
            return;
        }
        if (result.playerStateDelta() == null) {
            throw new ProtocolException("Visit TickFrame result is missing PlayerStateDelta");
        }
        PlayerStateDelta delta = result.playerStateDelta();
        if (!request.playerIdentity().playerId().equals(delta.playerId())) {
            throw new ProtocolException("PlayerStateDelta is for a different player");
        }
        if (request.playerIdentity().ownershipEpoch() != delta.ownershipEpoch()) {
            throw new ProtocolException("ownershipEpoch mismatch between request and delta");
        }
        if (delta.changed() && delta.playerPayloadIndex() >= 0) {
            int index = delta.playerPayloadIndex();
            if (index < 0 || index >= payloads.size()) {
                throw new ProtocolException("Missing payload for PlayerStateDelta");
            }
            byte[] payload = payloads.get(index);
            if (!SnapshotHash.sha256(payload).equals(delta.afterPlayerPayloadHash())) {
                throw new ProtocolException("PlayerStateDelta payload hash mismatch");
            }
        }
    }
}
