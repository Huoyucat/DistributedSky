package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.AtomicFiles;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Durable handoff journal for /island visit. The source release payload is
 * enough to recover the player on the source island unless the target COMMIT
 * marker exists, in which case the target baseline wins.
 */
public final class PlayerTransferStore {
    private static final Set<String> INTENT_FIELDS = Set.of(
            "protocolVersion", "transferId", "playerId",
            "sourceShardId", "targetShardId", "sourceOwnershipEpoch",
            "targetOwnershipEpoch", "createdAt");
    private static final Set<String> BASELINE_FIELDS = Set.of(
            "protocolVersion", "transferId", "playerId", "shardId",
            "ownershipEpoch", "lastAppliedSeq", "stateHash", "payloadHash",
            "payloadLength", "createdAt");

    private PlayerTransferStore() {
    }

    public static void start(
            Path root,
            UUID transferId,
            UUID playerId,
            String sourceShardId,
            String targetShardId,
            long sourceOwnershipEpoch,
            long targetOwnershipEpoch,
            Instant createdAt) throws IOException {
        Objects.requireNonNull(root, "root");
        Intent intent = new Intent(
                ProtocolConstants.PROTOCOL_VERSION,
                transferId,
                playerId,
                sourceShardId,
                targetShardId,
                sourceOwnershipEpoch,
                targetOwnershipEpoch,
                createdAt);
        Path playerRoot = root.resolve(playerId.toString());
        Files.createDirectories(playerRoot);
        AtomicFiles.requireAtomicMove(playerRoot);
        Path target = playerRoot.resolve(transferId.toString());
        if (Files.exists(target)) {
            return;
        }
        Path staging = playerRoot.resolve("." + transferId + ".tmp-" + UUID.randomUUID());
        Files.createDirectories(staging);
        try {
            JsonCodec.write(staging.resolve("intent.json"), intent);
            AtomicFiles.moveDirectory(staging, target);
        } finally {
            if (Files.exists(staging)) {
                AtomicFiles.deleteTree(staging);
            }
        }
    }

    public static void markSourceReleased(
            Path root,
            UUID playerId,
            UUID transferId,
            String shardId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            byte[] payload,
            Instant createdAt) throws IOException {
        writeBaseline(
                directory(root, playerId, transferId),
                "source-release",
                "SOURCE_RELEASED",
                transferId,
                playerId,
                shardId,
                ownershipEpoch,
                lastAppliedSeq,
                stateHash,
                payload,
                createdAt);
    }

    public static void markCommitted(
            Path root,
            UUID playerId,
            UUID transferId,
            String shardId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            byte[] payload,
            Instant createdAt) throws IOException {
        writeBaseline(
                directory(root, playerId, transferId),
                "target-commit",
                "COMMITTED",
                transferId,
                playerId,
                shardId,
                ownershipEpoch,
                lastAppliedSeq,
                stateHash,
                payload,
                createdAt);
    }

    public static List<RecoveredBaseline> recover(Path root)
            throws IOException, ProtocolException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(root)) {
            throw new IOException("Unsafe player transfer root: " + root);
        }
        List<RecoveredBaseline> result = new ArrayList<>();
        try (var players = Files.list(root)) {
            for (Path playerRoot : players.toList()) {
                if (!Files.isDirectory(playerRoot, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(playerRoot)) {
                    continue;
                }
                try (var transfers = Files.list(playerRoot)) {
                    for (Path transfer : transfers.toList()) {
                        if (!Files.isDirectory(transfer, LinkOption.NOFOLLOW_LINKS)
                                || Files.isSymbolicLink(transfer)) {
                            continue;
                        }
                        Path intentFile = transfer.resolve("intent.json");
                        if (!Files.isRegularFile(
                                intentFile, LinkOption.NOFOLLOW_LINKS)) {
                            continue;
                        }
                        JsonCodec.readStrict(
                                intentFile, Intent.class, INTENT_FIELDS);
                        RecoveredBaseline baseline = Files.exists(
                                transfer.resolve("COMMITTED"),
                                LinkOption.NOFOLLOW_LINKS)
                                ? readBaseline(transfer, "target-commit")
                                : Files.exists(
                                transfer.resolve("SOURCE_RELEASED"),
                                LinkOption.NOFOLLOW_LINKS)
                                ? readBaseline(transfer, "source-release")
                                : null;
                        if (baseline != null) {
                            result.add(baseline);
                        }
                    }
                }
            }
        }
        return result.stream()
                .sorted(Comparator.comparing(RecoveredBaseline::createdAt))
                .toList();
    }

    private static Path directory(Path root, UUID playerId, UUID transferId) {
        return root.resolve(playerId.toString()).resolve(transferId.toString());
    }

    private static void writeBaseline(
            Path directory,
            String prefix,
            String marker,
            UUID transferId,
            UUID playerId,
            String shardId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            byte[] payload,
            Instant createdAt) throws IOException {
        Files.createDirectories(directory);
        BaselineMetadata metadata = new BaselineMetadata(
                ProtocolConstants.PROTOCOL_VERSION,
                transferId,
                playerId,
                shardId,
                ownershipEpoch,
                lastAppliedSeq,
                stateHash,
                SnapshotHash.sha256(payload),
                payload.length,
                createdAt);
        AtomicFiles.writeBytes(directory.resolve(prefix + ".bin"), payload.clone());
        JsonCodec.write(directory.resolve(prefix + ".json"), metadata);
        Path markerFile = directory.resolve(marker);
        if (!Files.exists(markerFile, LinkOption.NOFOLLOW_LINKS)) {
            AtomicFiles.createMarker(
                    markerFile,
                    "createdAt=" + createdAt + System.lineSeparator());
        }
    }

    private static RecoveredBaseline readBaseline(Path directory, String prefix)
            throws IOException, ProtocolException {
        BaselineMetadata metadata = JsonCodec.readStrict(
                directory.resolve(prefix + ".json"),
                BaselineMetadata.class,
                BASELINE_FIELDS);
        byte[] payload = Files.readAllBytes(directory.resolve(prefix + ".bin"));
        if (payload.length != metadata.payloadLength()
                || !SnapshotHash.sha256(payload).equals(metadata.payloadHash())) {
            throw new ProtocolException(
                    "Player transfer baseline payload hash mismatch: "
                            + metadata.transferId());
        }
        return new RecoveredBaseline(
                metadata.playerId(),
                metadata.shardId(),
                metadata.ownershipEpoch(),
                metadata.lastAppliedSeq(),
                metadata.stateHash(),
                metadata.payloadHash(),
                payload,
                metadata.createdAt());
    }

    private record Intent(
            int protocolVersion,
            UUID transferId,
            UUID playerId,
            String sourceShardId,
            String targetShardId,
            long sourceOwnershipEpoch,
            long targetOwnershipEpoch,
            Instant createdAt
    ) {
        private Intent {
            if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION
                    || sourceOwnershipEpoch < 0
                    || targetOwnershipEpoch <= sourceOwnershipEpoch) {
                throw new IllegalArgumentException("Invalid transfer intent");
            }
        }
    }

    private record BaselineMetadata(
            int protocolVersion,
            UUID transferId,
            UUID playerId,
            String shardId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            String payloadHash,
            long payloadLength,
            Instant createdAt
    ) {
        private BaselineMetadata {
            if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION
                    || ownershipEpoch < 0
                    || lastAppliedSeq < 0
                    || payloadLength <= 0
                    || payloadLength > ProtocolConstants.MAX_WIRE_PAYLOAD_BYTES
                    || !SnapshotHash.isSha256(stateHash)
                    || !SnapshotHash.isSha256(payloadHash)) {
                throw new IllegalArgumentException(
                        "Invalid transfer baseline metadata");
            }
        }
    }

    public record RecoveredBaseline(
            UUID playerId,
            String shardId,
            long ownershipEpoch,
            long lastAppliedSeq,
            String stateHash,
            String payloadHash,
            byte[] payload,
            Instant createdAt
    ) {
        public RecoveredBaseline {
            payload = payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }
}
