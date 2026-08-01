package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.BlockCoordinate;
import io.github.huoyucat.distributedsky.common.ChunkCoordinate;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ShardDefinition;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerGuardTest {
    @Test
    void ownedChunkIsWritableWhileHaloAndOutsideRemainProtected() {
        WorkerGuard.configure(new ShardDefinition(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                "shard-a",
                ProtocolConstants.DIMENSION,
                new BlockCoordinate(1, 80, 1),
                new ChunkCoordinate(0, 0),
                "worker-a",
                ProtocolConstants.HALO_RADIUS));

        assertTrue(WorkerGuard.allowsBlock(0, 0));
        assertTrue(WorkerGuard.allowsBlock(15, 15));
        assertFalse(WorkerGuard.allowsBlock(16, 0));
        assertFalse(WorkerGuard.blocksTicket(ChunkPos.pack(2, 2)));
        assertTrue(WorkerGuard.blocksTicket(ChunkPos.pack(3, 0)));

        AABB inside = new AABB(1, 70, 1, 2, 71, 2);
        AABB crossing = new AABB(15.5, 70, 1, 16.5, 71, 2);
        assertTrue(WorkerGuard.crossesOwnedBoundary(inside, crossing));
        assertFalse(WorkerGuard.crossesOwnedBoundary(inside, inside));

        WorkerGuard.setPhase(WorkerGuard.Phase.COUNTING);
        assertTrue(WorkerGuard.simulationActive());
        WorkerGuard.setPhase(WorkerGuard.Phase.WAITING_ACK);
        assertTrue(WorkerGuard.pausesOverworld());
    }
}
