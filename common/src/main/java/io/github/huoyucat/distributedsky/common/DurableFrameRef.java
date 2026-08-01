package io.github.huoyucat.distributedsky.common;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static io.github.huoyucat.distributedsky.common.DurablePayloadRef.validateControlledRelativePath;

public record DurableFrameRef(
        UUID frameId,
        long stateRevision,
        TickRange tickRange,
        String frameHash,
        String metadataPath,
        String metadataHash,
        long metadataLength,
        List<DurablePayloadRef> worldPayloads,
        List<DurablePayloadRef> playerPayloads
) {

    public DurableFrameRef {
        Objects.requireNonNull(frameId, "frameId");
        Objects.requireNonNull(tickRange, "tickRange");
        Objects.requireNonNull(frameHash, "frameHash");
        Objects.requireNonNull(metadataPath, "metadataPath");
        Objects.requireNonNull(metadataHash, "metadataHash");
        Objects.requireNonNull(worldPayloads, "worldPayloads");
        Objects.requireNonNull(playerPayloads, "playerPayloads");

        if (stateRevision < 2) {
            throw new IllegalArgumentException(
                    "stateRevision must be >= 2 but was " + stateRevision);
        }
        if (tickRange.length() != ProtocolConstants.FRAME_TICKS) {
            throw new IllegalArgumentException(
                    "tickRange must have length " + ProtocolConstants.FRAME_TICKS
                            + " but was " + tickRange.length());
        }
        if (!SnapshotHash.isSha256(frameHash)) {
            throw new IllegalArgumentException(
                    "frameHash must be a lowercase SHA-256 hex string: " + frameHash);
        }
        validateControlledRelativePath(metadataPath);
        if (!metadataPath.endsWith(".json")) {
            throw new IllegalArgumentException(
                    "metadataPath must end with \".json\": " + metadataPath);
        }
        if (!SnapshotHash.isSha256(metadataHash)) {
            throw new IllegalArgumentException(
                    "metadataHash must be a lowercase SHA-256 hex string: " + metadataHash);
        }
        if (metadataLength < 1
                || metadataLength > ProtocolConstants.MAX_WIRE_METADATA_BYTES) {
            throw new IllegalArgumentException(
                    "metadataLength must be within 1.."
                            + ProtocolConstants.MAX_WIRE_METADATA_BYTES
                            + " but was " + metadataLength);
        }

        worldPayloads = List.copyOf(worldPayloads);
        playerPayloads = List.copyOf(playerPayloads);
        requireNaturalOrder(worldPayloads, "worldPayloads");
        requireNaturalOrder(playerPayloads, "playerPayloads");

        Set<String> paths = new HashSet<>();
        Set<Integer> indices = new HashSet<>();
        collectUnique(worldPayloads, paths, indices);
        collectUnique(playerPayloads, paths, indices);
    }

    private static void requireNaturalOrder(List<DurablePayloadRef> list, String name) {
        for (int i = 1; i < list.size(); i++) {
            if (list.get(i - 1).compareTo(list.get(i)) >= 0) {
                throw new IllegalArgumentException(
                        name + " must be in strict natural order");
            }
        }
    }

    private static void collectUnique(List<DurablePayloadRef> list,
                                      Set<String> paths, Set<Integer> indices) {
        for (DurablePayloadRef ref : list) {
            if (!paths.add(ref.relativePath())) {
                throw new IllegalArgumentException(
                        "duplicate relativePath across payloads: " + ref.relativePath());
            }
            if (!indices.add(ref.payloadIndex())) {
                throw new IllegalArgumentException(
                        "duplicate payloadIndex across payloads: " + ref.payloadIndex());
            }
        }
    }
}