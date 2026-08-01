package io.github.huoyucat.distributedsky.common;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ShardTopology {
    private ShardTopology() {
    }

    public static void validate(List<ShardDefinition> shards) throws ProtocolException {
        Set<String> shardIds = new HashSet<>();
        Set<String> workerIds = new HashSet<>();
        for (int left = 0; left < shards.size(); left++) {
            ShardDefinition shard = shards.get(left);
            if (!shardIds.add(shard.shardId())) {
                throw new ProtocolException("Duplicate shardId: " + shard.shardId());
            }
            if (!workerIds.add(shard.workerId())) {
                throw new ProtocolException("Worker is already bound: " + shard.workerId());
            }
            for (int right = left + 1; right < shards.size(); right++) {
                ShardDefinition other = shards.get(right);
                if (!shard.worldId().equals(other.worldId())) {
                    throw new ProtocolException("Shard registry mixes worldId values");
                }
                if (shard.haloOverlaps(other)) {
                    throw new ProtocolException("Shard halos overlap: "
                            + shard.shardId() + " and " + other.shardId());
                }
            }
        }
    }
}
