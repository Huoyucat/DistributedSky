package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.AtomicFiles;
import io.github.huoyucat.distributedsky.common.ComponentDelta;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.TickFrameResult;
import net.minecraft.server.level.ServerLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ShardWriteAheadLog {
    private static final Set<String> INTENT_FIELDS = Set.of(
            "protocolVersion", "shardId", "frameId", "baseRevision",
            "resultRevision", "frame", "components", "preparedAt");

    private ShardWriteAheadLog() {
    }

    public static PreparedWal prepare(
            CentralPaths paths,
            TickFrameResult frame,
            Map<ComponentKind, ComponentData> before,
            List<byte[]> framePayloads
    ) throws IOException, ProtocolException {
        Path root = paths.walDirectory(frame.shardId());
        Files.createDirectories(root);
        AtomicFiles.requireAtomicMove(root);
        Path target = root.resolve(frame.frameId().toString());
        if (Files.exists(target)) {
            WalIntent existing = JsonCodec.readStrict(
                    target.resolve("intent.json"), WalIntent.class, INTENT_FIELDS);
            if (!existing.frame().frameHash().equals(frame.frameHash())) {
                throw new ProtocolException(
                        "frameId replay carries different content: " + frame.frameId());
            }
            return new PreparedWal(target, existing, loadAfter(target, existing));
        }

        Path staging = root.resolve("." + frame.frameId() + ".tmp-" + UUID.randomUUID());
        Files.createDirectories(staging);
        try {
            List<WalComponent> records = new ArrayList<>();
            Map<ComponentKind, ComponentData> after = new EnumMap<>(ComponentKind.class);
            for (ComponentDelta delta : frame.components()) {
                ComponentData old = before.get(delta.key().kind());
                if (old == null) {
                    throw new ProtocolException("Missing before component " + delta.key().kind());
                }
                String beforeFile = writeIfPresent(staging, "before", old);
                ComponentData replacement;
                if (!delta.changed()) {
                    replacement = old;
                } else if (delta.absentAfter()) {
                    replacement = new ComponentData(
                            delta.key(), ProtocolConstants.ABSENT_HASH,
                            ProtocolConstants.ABSENT_HASH, new byte[0], true);
                } else {
                    if (delta.payloadIndex() < 0
                            || delta.payloadIndex() >= framePayloads.size()) {
                        throw new ProtocolException("Missing changed component payload");
                    }
                    byte[] payload = framePayloads.get(delta.payloadIndex());
                    if (!SnapshotHash.sha256(payload).equals(delta.payloadHash())) {
                        throw new ProtocolException("WAL payload hash mismatch");
                    }
                    replacement = new ComponentData(
                            delta.key(), delta.afterHash(), delta.payloadHash(),
                            payload, false);
                }
                String afterFile = writeIfPresent(staging, "after", replacement);
                after.put(delta.key().kind(), replacement);
                records.add(new WalComponent(
                        delta.key().kind(),
                        old.absent(), old.stateHash(), old.payloadHash(), beforeFile,
                        replacement.absent(), replacement.stateHash(),
                        replacement.payloadHash(), afterFile));
            }
            records.sort(Comparator.comparing(WalComponent::kind));
            WalIntent intent = new WalIntent(
                    ProtocolConstants.PROTOCOL_VERSION,
                    frame.shardId(),
                    frame.frameId(),
                    frame.baseRevision(),
                    frame.baseRevision() + 1,
                    frame,
                    records,
                    Instant.now());
            JsonCodec.write(staging.resolve("intent.json"), intent);
            AtomicFiles.moveDirectory(staging, target);
            return new PreparedWal(target, intent, Map.copyOf(after));
        } finally {
            if (Files.exists(staging)) {
                AtomicFiles.deleteTree(staging);
            }
        }
    }

    public static void markApplied(PreparedWal wal) throws IOException {
        Path marker = wal.directory().resolve("APPLIED");
        if (!Files.exists(marker)) {
            AtomicFiles.createMarker(marker,
                    "appliedAt=" + Instant.now() + System.lineSeparator());
        }
    }

    public static List<Path> unresolved(CentralPaths paths, String shardId) throws IOException {
        Path root = paths.walDirectory(shardId);
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (var directories = Files.list(root)) {
            return directories.filter(Files::isDirectory)
                    .filter(path -> Files.isRegularFile(path.resolve("intent.json")))
                    .filter(path -> !Files.exists(path.resolve("APPLIED")))
                    .filter(path -> !Files.exists(path.resolve("ROLLED_BACK")))
                    .sorted()
                    .toList();
        }
    }

    /**
     * Once a newer Snapshot is the atomic CURRENT baseline, applied frame WALs
     * at or below that revision are redundant Delta history and may be removed.
     * Unresolved and rolled-back WALs are retained for recovery/audit.
     */
    public static void pruneAppliedThrough(
            CentralPaths paths, String shardId, long snapshotRevision)
            throws IOException, ProtocolException {
        Path root = paths.walDirectory(shardId);
        if (!Files.isDirectory(root)) {
            return;
        }
        try (var directories = Files.list(root)) {
            for (Path directory : directories
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList()) {
                if (!Files.isRegularFile(directory.resolve("APPLIED"))
                        || !Files.isRegularFile(directory.resolve("intent.json"))) {
                    continue;
                }
                WalIntent intent = readIntent(directory);
                if (intent.resultRevision() <= snapshotRevision) {
                    AtomicFiles.deleteTree(directory);
                }
            }
        }
    }

    public static WalIntent readIntent(Path directory)
            throws IOException, ProtocolException {
        return JsonCodec.readStrict(
                directory.resolve("intent.json"), WalIntent.class, INTENT_FIELDS);
    }

    public static Map<ComponentKind, ComponentData> loadBefore(Path directory, WalIntent intent)
            throws IOException {
        return load(directory, intent, true);
    }

    public static Map<ComponentKind, ComponentData> loadAfter(Path directory, WalIntent intent)
            throws IOException {
        return load(directory, intent, false);
    }

    private static Map<ComponentKind, ComponentData> load(
            Path directory, WalIntent intent, boolean before) throws IOException {
        Map<ComponentKind, ComponentData> result = new EnumMap<>(ComponentKind.class);
        for (WalComponent component : intent.components()) {
            boolean absent = before ? component.beforeAbsent() : component.afterAbsent();
            String stateHash = before
                    ? component.beforeStateHash() : component.afterStateHash();
            String payloadHash = before
                    ? component.beforePayloadHash() : component.afterPayloadHash();
            String file = before ? component.beforeFile() : component.afterFile();
            byte[] payload = absent ? new byte[0] : Files.readAllBytes(directory.resolve(file));
            result.put(component.kind(), new ComponentData(
                    new io.github.huoyucat.distributedsky.common.ComponentKey(
                            component.kind(),
                            intent.frame().components().getFirst().key().chunk()),
                    stateHash, payloadHash, payload, absent));
        }
        return Map.copyOf(result);
    }

    private static String writeIfPresent(Path root, String prefix, ComponentData data)
            throws IOException {
        if (data.absent()) {
            return null;
        }
        String name = prefix + "-" + data.key().kind().name().toLowerCase() + ".nbt";
        AtomicFiles.writeBytes(root.resolve(name), data.payload());
        return name;
    }

    public static void apply(
            ServerLevel level,
            io.github.huoyucat.distributedsky.common.ShardDefinition shard,
            PreparedWal wal
    ) throws IOException, ProtocolException {
        for (ComponentKind kind : ComponentKind.values()) {
            ShardComponentStorage.write(level, wal.after().get(kind));
        }
    }

    public record PreparedWal(
            Path directory,
            WalIntent intent,
            Map<ComponentKind, ComponentData> after
    ) {
        public PreparedWal {
            after = Map.copyOf(after);
        }
    }
}
