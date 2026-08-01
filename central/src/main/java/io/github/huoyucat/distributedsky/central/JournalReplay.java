package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.DurableFrameRef;
import io.github.huoyucat.distributedsky.common.DurablePayloadRef;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ProtocolHashes;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.minecraft.CanonicalNbt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Strictly replays a verified durable batch chain over its base Snapshot. It
 * performs no Minecraft storage writes; callers materialize the returned owned
 * component state only after the entire chain verifies.
 */
public final class JournalReplay {
    private static final Set<String> RESULT_FIELDS = Set.of(
            "frameId", "requestId", "worldId", "shardId", "workerId",
            "leaseId", "fenceEpoch", "baseRevision", "tickRange",
            "previousFrameHash", "requestHash", "haloBeforeHash", "haloAfterHash",
            "components", "playerStateDelta", "clientEffects",
            "frameHash", "workerVersion", "completedAt", "success");

    private JournalReplay() {
    }

    public static ReplayResult replay(
            SnapshotBundle snapshot,
            JournalHead head,
            List<DeltaJournalStore.LoadedBatch> batches
    ) throws IOException, ProtocolException {
        SnapshotManifestV2 manifest = snapshot.manifest();
        if (!head.worldId().equals(manifest.shard().worldId())
                || !head.shardId().equals(manifest.shard().shardId())
                || !head.baseSnapshotId().equals(manifest.snapshotId())) {
            throw new ProtocolException("Journal HEAD does not belong to base Snapshot");
        }
        if (head.durableRevision() < manifest.stateRevision()
                || head.durableTick() < manifest.committedTick()) {
            throw new ProtocolException("Journal HEAD precedes base Snapshot");
        }

        EnumMap<ComponentKind, ComponentData> current =
                new EnumMap<>(ShardSnapshotService.ownedData(snapshot));
        long revision = manifest.stateRevision();
        long tick = manifest.committedTick();
        String frameHash = manifest.headFrameHash();
        int frameCount = 0;
        long deltaBytes = 0L;
        RecoveredPlayerState playerState =
                snapshot.playerState() == null
                        ? null
                        : new RecoveredPlayerState(
                                snapshot.playerState().playerId(),
                                snapshot.playerState().ownershipEpoch(),
                                snapshot.playerState().lastAppliedSeq(),
                                snapshot.playerState().stateHash(),
                                snapshot.playerState().payloadHash(),
                                snapshot.playerState().payload());

        for (DeltaJournalStore.LoadedBatch batch : batches) {
            for (DurableFrameRef ref : batch.manifest().frames()) {
                TickFrameResult frame = JsonCodec.readStrict(
                        resolveWithin(batch.directory(), ref.metadataPath()),
                        TickFrameResult.class,
                        RESULT_FIELDS);
                if (!frame.frameId().equals(ref.frameId())
                        || !frame.frameHash().equals(ref.frameHash())
                        || !ProtocolHashes.frameHash(frame).equals(frame.frameHash())) {
                    throw new ProtocolException(
                            "Frame metadata/hash differs from durable manifest: " + ref.frameId());
                }
                if (!frame.success()) {
                    throw new ProtocolException("Durable journal contains failed frame");
                }
                if (!frame.worldId().equals(head.worldId())
                        || !frame.shardId().equals(head.shardId())
                        || frame.baseRevision() != revision
                        || frame.tickRange().fromInclusive() != tick
                        || frame.tickRange().toExclusive() != Math.addExact(tick, 1L)
                        || !frame.previousFrameHash().equals(frameHash)) {
                    throw new ProtocolException(
                            "Durable frame chain is discontinuous at " + frame.frameId());
                }
                List<byte[]> payloads = loadPayloads(batch.directory(), ref);
                current = new EnumMap<>(FrameDeltaApplier.apply(frame, current, payloads));
                playerState = replayPlayer(frame, payloads, playerState);
                revision = Math.addExact(revision, 1L);
                tick = frame.tickRange().toExclusive();
                frameHash = frame.frameHash();
                frameCount = Math.addExact(frameCount, 1);
                deltaBytes = Math.addExact(deltaBytes, frame.payloadBytes());
            }
        }

        if (revision != head.durableRevision()
                || tick != head.durableTick()) {
            throw new ProtocolException("Replayed state does not reach durable HEAD");
        }
        if (frameCount == 0 && !frameHash.equals(manifest.headFrameHash())) {
            throw new ProtocolException("Empty journal changed the Snapshot frame head");
        }
        return new ReplayResult(
                Map.copyOf(current),
                revision,
                tick,
                frameHash,
                frameCount,
                deltaBytes,
                playerState);
    }

    private static RecoveredPlayerState replayPlayer(
            TickFrameResult frame,
            List<byte[]> payloads,
            RecoveredPlayerState current) throws ProtocolException {
        PlayerStateDelta delta = frame.playerStateDelta();
        if (delta == null) {
            return current;
        }
        boolean newOwnershipSession = current == null
                || !current.playerId().equals(delta.playerId())
                || current.ownershipEpoch() != delta.ownershipEpoch();
        if (newOwnershipSession) {
            if (!delta.carriesPayload()) {
                throw new ProtocolException(
                        "New durable player ownership session omitted its baseline payload");
            }
        } else {
            if (!current.stateHash().equals(delta.beforePlayerHash())
                    || !current.payloadHash().equals(
                    delta.beforePlayerPayloadHash())) {
                throw new ProtocolException(
                        "Durable player state/hash chain is discontinuous");
            }
            if (delta.lastAppliedSeq() < current.lastAppliedSeq()) {
                throw new ProtocolException(
                        "Durable player input head moved backwards");
            }
        }

        byte[] payload = newOwnershipSession ? null : current.payload();
        if (delta.carriesPayload()) {
            int index = delta.playerPayloadIndex();
            if (index < 0 || index >= payloads.size()) {
                throw new ProtocolException(
                        "Durable player payload index is out of range");
            }
            payload = payloads.get(index).clone();
            try {
                if (!delta.afterPlayerHash().equals(CanonicalNbt.stateHash(
                        CanonicalNbt.decodePayload(payload)))) {
                    throw new ProtocolException(
                            "Durable player canonical state hash mismatch");
                }
            } catch (IOException exception) {
                throw new ProtocolException(
                        "Durable player payload is not canonical NBT",
                        exception);
            }
        }
        return new RecoveredPlayerState(
                delta.playerId(),
                delta.ownershipEpoch(),
                delta.lastAppliedSeq(),
                delta.afterPlayerHash(),
                delta.afterPlayerPayloadHash(),
                payload);
    }

    private static List<byte[]> loadPayloads(Path root, DurableFrameRef frame)
            throws IOException, ProtocolException {
        int count = 0;
        for (DurablePayloadRef ref : frame.worldPayloads()) {
            count = Math.max(count, Math.addExact(ref.payloadIndex(), 1));
        }
        for (DurablePayloadRef ref : frame.playerPayloads()) {
            count = Math.max(count, Math.addExact(ref.payloadIndex(), 1));
        }
        List<byte[]> payloads = new ArrayList<>(java.util.Collections.nCopies(count, null));
        for (DurablePayloadRef ref : frame.worldPayloads()) {
            putPayload(root, payloads, ref);
        }
        for (DurablePayloadRef ref : frame.playerPayloads()) {
            putPayload(root, payloads, ref);
        }
        for (int index = 0; index < payloads.size(); index++) {
            if (payloads.get(index) == null) {
                throw new ProtocolException(
                        "Durable frame payload indices are not contiguous at " + index);
            }
        }
        return List.copyOf(payloads);
    }

    private static void putPayload(
            Path root, List<byte[]> payloads, DurablePayloadRef ref)
            throws IOException, ProtocolException {
        if (payloads.get(ref.payloadIndex()) != null) {
            throw new ProtocolException(
                    "Duplicate durable payload index " + ref.payloadIndex());
        }
        payloads.set(ref.payloadIndex(), Files.readAllBytes(
                resolveWithin(root, ref.relativePath())));
    }

    private static Path resolveWithin(Path root, String relative) throws ProtocolException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(relative).normalize();
        if (!resolved.startsWith(normalizedRoot)) {
            throw new ProtocolException("Journal path escapes batch: " + relative);
        }
        return resolved;
    }

    public record ReplayResult(
            Map<ComponentKind, ComponentData> components,
            long stateRevision,
            long committedTick,
            String headFrameHash,
            int framesSinceSnapshot,
            long deltaBytesSinceSnapshot,
            RecoveredPlayerState playerState
    ) {
        public ReplayResult {
            components = Map.copyOf(components);
        }
    }

    public record RecoveredPlayerState(
            UUID playerId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            String payloadHash,
            byte[] payload
    ) {
        public RecoveredPlayerState {
            payload = payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }
}
