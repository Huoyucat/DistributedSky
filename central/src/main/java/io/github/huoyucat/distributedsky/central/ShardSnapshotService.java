package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.BootstrapFile;
import io.github.huoyucat.distributedsky.common.BuildFingerprint;
import io.github.huoyucat.distributedsky.common.ComponentKind;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ProtocolHashes;
import io.github.huoyucat.distributedsky.common.ShardStateRecord;
import io.github.huoyucat.distributedsky.common.SnapshotComponent;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import io.github.huoyucat.distributedsky.common.SnapshotManifestV2;
import io.github.huoyucat.distributedsky.common.SnapshotV2Validator;
import io.github.huoyucat.distributedsky.minecraft.HaloSemanticNbt;
import net.minecraft.server.level.ServerLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public final class ShardSnapshotService {
    private ShardSnapshotService() {
    }

    public static SnapshotBundle capture(
            ServerLevel level, CentralPaths paths, ShardStateRecord state)
            throws IOException, ProtocolException {
        List<ComponentData> data = ShardComponentStorage.readHalo(level, state.shard());
        List<byte[]> payloads = new ArrayList<>();
        List<SnapshotComponent> components = new ArrayList<>(data.size());
        for (ComponentData component : data) {
            int index = component.absent() ? -1 : payloads.size();
            if (!component.absent()) {
                payloads.add(component.payload());
            }
            boolean owned = state.shard().owns(
                    component.key().chunk().x(),
                    component.key().chunk().z());
            String stateHash = owned
                    ? component.stateHash()
                    : HaloSemanticNbt.stateHash(
                            component.key().kind(),
                            component.absent(),
                            component.payload());
            components.add(new SnapshotComponent(
                    component.key(),
                    stateHash,
                    component.payloadHash(),
                    component.payload().length,
                    index,
                    component.absent()));
        }
        components.sort(Comparator.naturalOrder());

        List<PathEntry> bootstrapEntries = collectBootstrapFiles(paths.worldDirectory());
        List<BootstrapFile> bootstrapFiles = new ArrayList<>(bootstrapEntries.size());
        ProtocolHashes.Builder datapackHash = new ProtocolHashes.Builder("dsky-datapacks-v2");
        for (PathEntry entry : bootstrapEntries) {
            byte[] bytes = Files.readAllBytes(entry.path());
            int index = payloads.size();
            payloads.add(bytes);
            String hash = SnapshotHash.sha256(bytes);
            bootstrapFiles.add(new BootstrapFile(
                    entry.relative(), hash, bytes.length, index));
            if (entry.relative().startsWith("datapacks/")) {
                datapackHash.add(entry.relative()).add(hash);
            }
        }
        bootstrapFiles.sort(Comparator.naturalOrder());

        String haloHash = ProtocolHashes.componentSetHash(
                components.stream()
                        .filter(component -> !state.shard().owns(
                                component.key().chunk().x(), component.key().chunk().z()))
                        .toList());
        SnapshotManifestV2 manifest = new SnapshotManifestV2(
                ProtocolConstants.PROTOCOL_VERSION,
                UUID.randomUUID(),
                state.snapshotGeneration() + 1,
                state.shard(),
                state.stateRevision(),
                state.committedTick(),
                state.headFrameHash(),
                haloHash,
                BuildFingerprint.current(),
                datapackHash.finish(),
                Instant.now(),
                components,
                bootstrapFiles);
        SnapshotV2Validator.validatePayloads(manifest, payloads);
        return new SnapshotBundle(manifest, payloads);
    }

    public static java.util.Map<ComponentKind, ComponentData> ownedData(
            SnapshotBundle bundle) throws ProtocolException {
        java.util.EnumMap<ComponentKind, ComponentData> result =
                new java.util.EnumMap<>(ComponentKind.class);
        for (SnapshotComponent component : bundle.manifest().components()) {
            if (!bundle.manifest().shard().owns(
                    component.key().chunk().x(), component.key().chunk().z())) {
                continue;
            }
            byte[] payload = component.absent()
                    ? new byte[0] : bundle.payloads().get(component.payloadIndex());
            result.put(component.key().kind(), new ComponentData(
                    component.key(), component.stateHash(), component.payloadHash(),
                    payload, component.absent()));
        }
        if (result.size() != ComponentKind.values().length) {
            throw new ProtocolException("Snapshot omits owned components");
        }
        return java.util.Map.copyOf(result);
    }

    private static List<PathEntry> collectBootstrapFiles(Path world)
            throws IOException, ProtocolException {
        List<PathEntry> files = new ArrayList<>();
        addRequired(files, world, "level.dat");
        addRequired(files, world, ProtocolConstants.WORLD_GEN_SETTINGS);
        Path datapacks = world.resolve("datapacks");
        if (Files.exists(datapacks)) {
            try (var paths = Files.walk(datapacks)) {
                for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                    if (Files.isSymbolicLink(path)) {
                        throw new ProtocolException(
                                "Symbolic links are forbidden in datapacks: " + path);
                    }
                    String relative = world.relativize(path).toString().replace('\\', '/');
                    files.add(new PathEntry(relative, path));
                }
            }
        }
        files.sort(Comparator.comparing(PathEntry::relative));
        return files;
    }

    private static void addRequired(List<PathEntry> files, Path world, String relative)
            throws ProtocolException {
        Path path = world.resolve(relative);
        if (!Files.isRegularFile(path) || Files.isSymbolicLink(path)) {
            throw new ProtocolException("Required bootstrap file is missing: " + path);
        }
        files.add(new PathEntry(relative, path));
    }

    private record PathEntry(String relative, Path path) {
    }
}
