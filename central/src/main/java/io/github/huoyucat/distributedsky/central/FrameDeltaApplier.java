package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ComponentKey;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameResult;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure in-memory transformer that turns a validated {@link TickFrameResult} plus
 * the shard's authoritative {@code before} component state into the resulting
 * per-kind {@link ComponentData} snapshot, validating every protocol invariant
 * the central adapter must enforce before touching durable storage. The class
 * holds no state and performs no IO; {@link ShardWriteAheadLog#prepare} performs
 * the durable analogue and is kept as the reference transform only.
 */
public final class FrameDeltaApplier {
    private FrameDeltaApplier() {
    }

    public static Map<ComponentKind, ComponentData> apply(
            TickFrameResult frame,
            Map<ComponentKind, ComponentData> before,
            List<byte[]> payloads
    ) throws ProtocolException {
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(payloads, "payloads");
        for (ComponentData entry : before.values()) {
            if (entry == null) {
                throw new ProtocolException("Null before component");
            }
        }
        for (byte[] payload : payloads) {
            if (payload == null) {
                throw new ProtocolException("Null payload entry");
            }
        }

        EnumSet<ComponentKind> seen = EnumSet.noneOf(ComponentKind.class);
        EnumMap<ComponentKind, ComponentData> result = new EnumMap<>(ComponentKind.class);
        Set<Integer> referenced = new HashSet<>();

        for (ComponentDelta delta : frame.components()) {
            ComponentKind kind = delta.key().kind();
            if (!seen.add(kind)) {
                throw new ProtocolException("Duplicate component delta kind: " + kind);
            }
            ComponentData old = before.get(kind);
            if (old == null) {
                throw new ProtocolException("Missing before component: " + kind);
            }
            if (!old.key().equals(delta.key())) {
                throw new ProtocolException("Before component key mismatch: " + kind);
            }
            if (!old.stateHash().equals(delta.beforeHash())) {
                throw new ProtocolException("Before state hash mismatch: " + kind);
            }

            ComponentData replacement;
            if (!delta.changed()) {
                replacement = old;
            } else if (delta.absentAfter()) {
                replacement = new ComponentData(
                        delta.key(),
                        ProtocolConstants.ABSENT_HASH,
                        ProtocolConstants.ABSENT_HASH,
                        new byte[0],
                        true);
            } else {
                int index = delta.payloadIndex();
                if (index < 0 || index >= payloads.size()) {
                    throw new ProtocolException("Component payload index out of range: " + kind);
                }
                byte[] payload = payloads.get(index);
                if (payload.length != delta.payloadLength()) {
                    throw new ProtocolException("Component payload length mismatch: " + kind);
                }
                if (!SnapshotHash.sha256(payload).equals(delta.payloadHash())) {
                    throw new ProtocolException("Component payload hash mismatch: " + kind);
                }
                referenced.add(index);
                replacement = new ComponentData(
                        delta.key(),
                        delta.afterHash(),
                        delta.payloadHash(),
                        payload,
                        false);
            }
            result.put(kind, replacement);
        }

        if (seen.size() != ComponentKind.values().length) {
            throw new ProtocolException("Frame does not represent every component kind");
        }

        PlayerStateDelta player = frame.playerStateDelta();
        if (player != null && player.carriesPayload()) {
            int index = player.playerPayloadIndex();
            if (index < 0 || index >= payloads.size()) {
                throw new ProtocolException("Player payload index out of range");
            }
            byte[] payload = payloads.get(index);
            if (!SnapshotHash.sha256(payload).equals(player.afterPlayerPayloadHash())) {
                throw new ProtocolException("Player payload hash mismatch");
            }
            referenced.add(index);
        }

        ClientEffectBatch effects = frame.clientEffects();
        if (effects != null) {
            for (ClientEffectBatch.ClientEffect effect : effects.effects()) {
                int index = effect.payloadIndex();
                if (index < 0) {
                    continue;
                }
                if (index >= payloads.size()) {
                    throw new ProtocolException("Effect payload index out of range");
                }
                byte[] payload = payloads.get(index);
                if (payload.length != effect.payloadLength()) {
                    throw new ProtocolException("Effect payload length mismatch");
                }
                if (!SnapshotHash.sha256(payload).equals(effect.dataHash())) {
                    throw new ProtocolException("Effect payload hash mismatch");
                }
                referenced.add(index);
            }
        }

        for (int i = 0; i < payloads.size(); i++) {
            if (!referenced.contains(i)) {
                throw new ProtocolException("Unreferenced payload at index " + i);
            }
        }

        return Map.copyOf(result);
    }
}
