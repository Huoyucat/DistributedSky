package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import io.github.huoyucat.distributedsky.common.ShardStateRecord;
import io.github.huoyucat.distributedsky.common.ShardTopology;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.UnaryOperator;

public record CentralRegistryState(
        int protocolVersion,
        UUID worldId,
        long registryRevision,
        List<ShardStateRecord> shards,
        Instant updatedAt
) {
    public CentralRegistryState {
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(updatedAt, "updatedAt");
        shards = List.copyOf(Objects.requireNonNull(shards, "shards"));
        if (protocolVersion != ProtocolConstants.PROTOCOL_VERSION || registryRevision < 1) {
            throw new IllegalArgumentException("Invalid Central registry version");
        }
        if (!shards.equals(shards.stream()
                .sorted(Comparator.comparing(value -> value.shard().shardId())).toList())) {
            throw new IllegalArgumentException("Shard registry must be sorted");
        }
        for (ShardStateRecord shard : shards) {
            if (!worldId.equals(shard.shard().worldId())) {
                throw new IllegalArgumentException("Shard worldId differs from registry");
            }
        }
    }

    public static CentralRegistryState fresh() {
        return new CentralRegistryState(
                ProtocolConstants.PROTOCOL_VERSION,
                UUID.randomUUID(),
                1,
                List.of(),
                Instant.now());
    }

    public void validate() throws ProtocolException {
        ShardTopology.validate(shards.stream().map(ShardStateRecord::shard).toList());
    }

    public ShardStateRecord requireShard(String shardId) throws ProtocolException {
        return shards.stream()
                .filter(value -> value.shard().shardId().equals(shardId))
                .findFirst()
                .orElseThrow(() -> new ProtocolException("Unknown shardId: " + shardId));
    }

    public CentralRegistryState register(ShardDefinition definition) throws ProtocolException {
        List<ShardStateRecord> next = new ArrayList<>(shards);
        next.add(ShardStateRecord.registered(definition));
        next.sort(Comparator.comparing(value -> value.shard().shardId()));
        ShardTopology.validate(next.stream().map(ShardStateRecord::shard).toList());
        return new CentralRegistryState(
                protocolVersion, worldId, registryRevision + 1, next, Instant.now());
    }

    public CentralRegistryState update(String shardId, UnaryOperator<ShardStateRecord> operation)
            throws ProtocolException {
        List<ShardStateRecord> next = new ArrayList<>(shards);
        boolean found = false;
        for (int index = 0; index < next.size(); index++) {
            if (next.get(index).shard().shardId().equals(shardId)) {
                next.set(index, Objects.requireNonNull(operation.apply(next.get(index))));
                found = true;
                break;
            }
        }
        if (!found) {
            throw new ProtocolException("Unknown shardId: " + shardId);
        }
        return new CentralRegistryState(
                protocolVersion, worldId, registryRevision + 1, next, Instant.now());
    }

    public CentralRegistryState remove(String shardId) throws ProtocolException {
        List<ShardStateRecord> next = new ArrayList<>(shards);
        if (!next.removeIf(value -> value.shard().shardId().equals(shardId))) {
            throw new ProtocolException("Unknown shardId: " + shardId);
        }
        return new CentralRegistryState(
                protocolVersion, worldId, registryRevision + 1, next, Instant.now());
    }
}
