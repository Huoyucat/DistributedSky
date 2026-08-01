package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ClientEffectBatch;
import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.DurableBatchManifest;
import io.github.huoyucat.distributedsky.common.DurableFrameRef;
import io.github.huoyucat.distributedsky.common.DurablePayloadRef;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.PlayerStateDelta;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import io.github.huoyucat.distributedsky.common.TickRange;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Pure in-memory encoder that flattens a sequence of validated worker
 * {@link TickFrameResult}s (plus their payloads) into an immutable
 * {@link DurableBatchManifest} together with the in-memory file set the durable
 * journal would publish. The component performs no IO and mutates no state: it
 * only reads its inputs, validates the cross-frame protocol invariants the
 * central adapter must enforce before touching storage, and returns a defensive
 * {@link EncodedBatch}.
 *
 * <p>Frame {@code i} (zero-based) within the batch is required to represent the
 * transition from {@code head.durableRevision + i} to {@code head.durableRevision + i + 1}
 * over the single tick {@code [head.durableTick + i, head.durableTick + i + 1)}.
 * Every payload index referenced by the frame is classified as either a world
 * payload (a {@code changed + present} component delta) or a player payload
 * (a {@code changed} player-state delta or a {@link ClientEffectBatch} effect
 * with {@code payloadIndex >= 0}); an index referenced by both is stored only
 * under {@code world}, as the journal writes each payload exactly once.
 */
public final class JournalBatchEncoder {
    private JournalBatchEncoder() {
    }

    /**
     * One accepted worker frame: its authoritative {@link TickFrameResult}
     * metadata and the ordered list of raw payload byte arrays the worker
     * attached to the frame (indices match the {@code payloadIndex} fields
     * declared inside {@code result}). The record deep-copies its inputs and
     * forbids {@code null} entries so that an {@link AcceptedFrame} is an
     * immutable, self-contained snapshot of the worker frame.
     */
    public static final class AcceptedFrame {
        private final TickFrameResult result;
        private final List<byte[]> payloads;

        public AcceptedFrame(TickFrameResult result, List<byte[]> payloads) {
            Objects.requireNonNull(result, "result");
            Objects.requireNonNull(payloads, "payloads");
            this.result = defensiveCopyResult(result);
            List<byte[]> copy = new ArrayList<>(payloads.size());
            for (byte[] payload : payloads) {
                Objects.requireNonNull(payload, "payload entry");
                copy.add(payload.clone());
            }
            this.payloads = List.copyOf(copy);
        }

        public TickFrameResult result() {
            return defensiveCopyResult(result);
        }

        public List<byte[]> payloads() {
            List<byte[]> out = new ArrayList<>(payloads.size());
            for (byte[] payload : payloads) {
                out.add(payload.clone());
            }
            return List.copyOf(out);
        }
    }

    /**
     * The encoded batch: the computed {@link DurableBatchManifest} plus the
     * in-memory file set keyed by the manifest's controlled relative paths.
     * The file map is deep-copied on construction and every accessor returns a
     * fresh defensive copy so callers cannot mutate the stored bytes through
     * the returned references.
     */
    public static final class EncodedBatch {
        private final DurableBatchManifest manifest;
        private final Map<String, byte[]> files;

        public EncodedBatch(DurableBatchManifest manifest, Map<String, byte[]> files) {
            Objects.requireNonNull(manifest, "manifest");
            Objects.requireNonNull(files, "files");
            this.manifest = manifest;
            Map<String, byte[]> copy = new LinkedHashMap<>(files.size());
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                Objects.requireNonNull(entry.getKey(), "file path");
                Objects.requireNonNull(entry.getValue(), "file bytes");
                copy.put(entry.getKey(), entry.getValue().clone());
            }
            this.files = Map.copyOf(copy);
        }

        public DurableBatchManifest manifest() {
            return manifest;
        }

        public Map<String, byte[]> files() {
            Map<String, byte[]> out = new LinkedHashMap<>(files.size());
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                out.put(entry.getKey(), entry.getValue().clone());
            }
            return java.util.Collections.unmodifiableMap(out);
        }

        public byte[] file(String relativePath) {
            byte[] bytes = files.get(relativePath);
            return bytes == null ? null : bytes.clone();
        }
    }

    public static EncodedBatch encode(JournalHead head, List<AcceptedFrame> frames,
                                       UUID batchId, Instant createdAt)
            throws ProtocolException {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(frames, "frames");
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(createdAt, "createdAt");

        int count = frames.size();
        if (count < 1 || count > ProtocolConstants.JOURNAL_BATCH_TICKS) {
            throw new ProtocolException("frames count must be within 1.."
                    + ProtocolConstants.JOURNAL_BATCH_TICKS + " but was " + count);
        }
        for (int i = 0; i < count; i++) {
            if (frames.get(i) == null) {
                throw new ProtocolException("null accepted frame at index " + i);
            }
        }

        List<DurableFrameRef> frameRefs = new ArrayList<>(count);
        Map<String, byte[]> files = new LinkedHashMap<>();
        UUID[] frameIds = new UUID[count];
        String previousFrameHash = null;

        for (int i = 0; i < count; i++) {
            AcceptedFrame accepted = frames.get(i);
            TickFrameResult result = accepted.result();
            List<byte[]> payloads = accepted.payloads();

            for (int p = 0; p < payloads.size(); p++) {
                if (payloads.get(p) == null) {
                    throw new ProtocolException("null payload at frame " + i + " index " + p);
                }
            }

            if (!result.worldId().equals(head.worldId())) {
                throw new ProtocolException("frame " + i + " worldId mismatch");
            }
            if (!result.shardId().equals(head.shardId())) {
                throw new ProtocolException("frame " + i + " shardId mismatch");
            }

            long expectedBaseRevision;
            long expectedFrom;
            long expectedTo;
            try {
                expectedBaseRevision = Math.addExact(head.durableRevision(), i);
                expectedFrom = Math.addExact(head.durableTick(), i);
                expectedTo = Math.addExact(expectedFrom, 1L);
            } catch (ArithmeticException overflow) {
                throw new ProtocolException(
                        "frame " + i + " revision/tick computation overflows long",
                        overflow);
            }
            if (result.baseRevision() != expectedBaseRevision) {
                throw new ProtocolException("frame " + i + " baseRevision must be "
                        + expectedBaseRevision + " but was " + result.baseRevision());
            }
            if (result.tickRange().fromInclusive() != expectedFrom
                    || result.tickRange().toExclusive() != expectedTo) {
                throw new ProtocolException("frame " + i + " tickRange must be ["
                        + expectedFrom + "," + expectedTo + ") but was ["
                        + result.tickRange().fromInclusive() + ","
                        + result.tickRange().toExclusive() + ")");
            }

            if (i > 0 && !result.previousFrameHash().equals(previousFrameHash)) {
                throw new ProtocolException("frame " + i
                        + " previousFrameHash must equal previous frame hash");
            }

            UUID frameId = result.frameId();
            for (int j = 0; j < i; j++) {
                if (frameIds[j].equals(frameId)) {
                    throw new ProtocolException("duplicate frameId: " + frameId);
                }
            }
            frameIds[i] = frameId;

            String metadataPath = "frames/" + String.format("%02d", i) + "/result.json";
            byte[] metadata = JsonCodec.toJsonBytes(result);
            String metadataHash = SnapshotHash.sha256(metadata);
            long metadataLength = metadata.length;

            TreeMap<Integer, PayloadRef> worldRefs = new TreeMap<>();
            TreeMap<Integer, PayloadRef> playerRefs = new TreeMap<>();

            for (ComponentDelta delta : result.components()) {
                if (delta.changed() && !delta.absentAfter()) {
                    int index = delta.payloadIndex();
                    if (index < 0 || index >= payloads.size()) {
                        throw new ProtocolException("frame " + i
                                + " component payload index out of range: " + index);
                    }
                    byte[] payload = payloads.get(index);
                    if (payload.length != delta.payloadLength()) {
                        throw new ProtocolException("frame " + i
                                + " component payload length mismatch at index " + index);
                    }
                    if (!SnapshotHash.sha256(payload).equals(delta.payloadHash())) {
                        throw new ProtocolException("frame " + i
                                + " component payload hash mismatch at index " + index);
                    }
                    addRef(worldRefs, index, delta.payloadHash(), delta.payloadLength(), i, "world");
                }
            }

            PlayerStateDelta player = result.playerStateDelta();
            if (player != null && player.carriesPayload()) {
                int index = player.playerPayloadIndex();
                if (index < 0 || index >= payloads.size()) {
                    throw new ProtocolException("frame " + i
                            + " player payload index out of range: " + index);
                }
                byte[] payload = payloads.get(index);
                if (!SnapshotHash.sha256(payload).equals(player.afterPlayerPayloadHash())) {
                    throw new ProtocolException("frame " + i
                            + " player payload hash mismatch at index " + index);
                }
                addRef(playerRefs, index, player.afterPlayerPayloadHash(),
                        payload.length, i, "player");
            }

            ClientEffectBatch effects = result.clientEffects();
            if (effects != null) {
                for (ClientEffectBatch.ClientEffect effect : effects.effects()) {
                    int index = effect.payloadIndex();
                    if (index < 0) {
                        continue;
                    }
                    if (index >= payloads.size()) {
                        throw new ProtocolException("frame " + i
                                + " effect payload index out of range: " + index);
                    }
                    byte[] payload = payloads.get(index);
                    if (payload.length != effect.payloadLength()) {
                        throw new ProtocolException("frame " + i
                                + " effect payload length mismatch at index " + index);
                    }
                    if (!SnapshotHash.sha256(payload).equals(effect.dataHash())) {
                        throw new ProtocolException("frame " + i
                                + " effect payload hash mismatch at index " + index);
                    }
                    addRef(playerRefs, index, effect.dataHash(),
                            effect.payloadLength(), i, "player");
                }
            }

            List<DurablePayloadRef> worldList = new ArrayList<>(worldRefs.size());
            List<DurablePayloadRef> playerList = new ArrayList<>(playerRefs.size());
            Set<Integer> referenced = new java.util.HashSet<>();
            for (Map.Entry<Integer, PayloadRef> e : worldRefs.entrySet()) {
                worldList.add(makePayloadRef(i, "world", e.getKey(), e.getValue()));
                referenced.add(e.getKey());
            }
            for (Map.Entry<Integer, PayloadRef> e : playerRefs.entrySet()) {
                if (worldRefs.containsKey(e.getKey())) {
                    continue;
                }
                playerList.add(makePayloadRef(i, "player", e.getKey(), e.getValue()));
                referenced.add(e.getKey());
            }
            for (int p = 0; p < payloads.size(); p++) {
                if (!referenced.contains(p)) {
                    throw new ProtocolException(
                            "frame " + i + " unreferenced payload at index " + p);
                }
            }

            DurableFrameRef frameRef = new DurableFrameRef(
                    frameId,
                    Math.addExact(expectedBaseRevision, 1L),
                    new TickRange(expectedFrom, expectedTo),
                    result.frameHash(),
                    metadataPath,
                    metadataHash,
                    metadataLength,
                    List.copyOf(worldList),
                    List.copyOf(playerList));
            frameRefs.add(frameRef);

            files.put(metadataPath, metadata);
            for (DurablePayloadRef ref : worldList) {
                files.put(ref.relativePath(), payloads.get(ref.payloadIndex()).clone());
            }
            for (DurablePayloadRef ref : playerList) {
                files.put(ref.relativePath(), payloads.get(ref.payloadIndex()).clone());
            }

            previousFrameHash = result.frameHash();
        }

        long endRevision;
        long endTick;
        try {
            endRevision = Math.addExact(head.durableRevision(), count);
            endTick = Math.addExact(head.durableTick(), count);
        } catch (ArithmeticException overflow) {
            throw new ProtocolException("batch revision/tick computation overflows long", overflow);
        }
        DurableBatchManifest raw = new DurableBatchManifest(
                head.protocolVersion(),
                batchId,
                head.worldId(),
                head.shardId(),
                head.baseSnapshotId(),
                head.durableRevision(),
                endRevision,
                head.durableTick(),
                endTick,
                head.lastBatchHash(),
                List.copyOf(frameRefs),
                createdAt,
                ProtocolConstants.ABSENT_HASH);
        DurableBatchManifest manifest = raw.withComputedHash();
        return new EncodedBatch(manifest, files);
    }

    private static void addRef(TreeMap<Integer, PayloadRef> map, int index,
                               String hash, long length, int frame, String group)
            throws ProtocolException {
        PayloadRef existing = map.get(index);
        if (existing != null) {
            if (!existing.hash().equals(hash) || existing.length() != length) {
                throw new ProtocolException("frame " + frame + " " + group
                        + " payload index " + index
                        + " declares conflicting hash or length");
            }
        } else {
            map.put(index, new PayloadRef(hash, length));
        }
    }

    private static DurablePayloadRef makePayloadRef(int frame, String group,
                                                    int index, PayloadRef ref) {
        String path = "frames/" + String.format("%02d", frame) + "/" + group + "/"
                + String.format("%03d", index) + ".bin";
        return new DurablePayloadRef(path, ref.hash(), ref.length(), index);
    }

    private static TickFrameResult defensiveCopyResult(TickFrameResult result) {
        PlayerStateDelta player = result.playerStateDelta();
        if (player != null) {
            player = new PlayerStateDelta(
                    player.playerId(), player.ownershipEpoch(), player.lastAppliedSeq(),
                    player.appliedSeqs().clone(), player.rejectedSeqs().clone(),
                    player.beforePlayerHash(), player.afterPlayerHash(),
                    player.beforePlayerPayloadHash(), player.afterPlayerPayloadHash(),
                    player.playerPayloadIndex());
        }
        ClientEffectBatch effects = result.clientEffects();
        if (effects != null) {
            effects = new ClientEffectBatch(effects.effects());
        }
        return new TickFrameResult(
                result.frameId(), result.requestId(), result.worldId(), result.shardId(),
                result.workerId(), result.leaseId(), result.fenceEpoch(), result.baseRevision(),
                result.tickRange(), result.previousFrameHash(), result.requestHash(),
                result.haloBeforeHash(), result.haloAfterHash(), result.components(),
                player, effects, result.frameHash(), result.workerVersion(),
                result.completedAt(), result.success());
    }

    private record PayloadRef(String hash, long length) {
    }
}
