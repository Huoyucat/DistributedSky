package io.github.huoyucat.distributedsky.common;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class SnapshotV2Validator {
    private SnapshotV2Validator() {
    }

    public static void validatePayloads(
            SnapshotManifestV2 manifest, List<byte[]> payloads) throws ProtocolException {
        Set<Integer> used = new HashSet<>();
        for (SnapshotComponent component : manifest.components()) {
            if (component.absent()) {
                continue;
            }
            int index = component.payloadIndex();
            if (index < 0 || index >= payloads.size() || !used.add(index)) {
                throw new ProtocolException("Invalid or duplicate snapshot payload index: " + index);
            }
            byte[] payload = payloads.get(index);
            if (payload.length != component.payloadLength()
                    || !SnapshotHash.sha256(payload).equals(component.payloadHash())) {
                throw new ProtocolException("Snapshot payload mismatch for " + component.key());
            }
        }
        for (BootstrapFile file : manifest.bootstrapFiles()) {
            int index = file.payloadIndex();
            if (index < 0 || index >= payloads.size() || !used.add(index)) {
                throw new ProtocolException(
                        "Invalid or duplicate bootstrap payload index: " + index);
            }
            byte[] payload = payloads.get(index);
            if (payload.length != file.payloadLength()
                    || !SnapshotHash.sha256(payload).equals(file.payloadHash())) {
                throw new ProtocolException(
                        "Bootstrap payload mismatch for " + file.relativePath());
            }
        }
        if (used.size() != payloads.size()) {
            throw new ProtocolException("Snapshot contains unreferenced payloads");
        }
        String actualHalo = ProtocolHashes.componentSetHash(
                manifest.components().stream()
                        .filter(component -> !manifest.shard().owns(
                                component.key().chunk().x(), component.key().chunk().z()))
                        .toList());
        if (!actualHalo.equals(manifest.haloHash())) {
            throw new ProtocolException("Snapshot haloHash mismatch");
        }
    }
}
