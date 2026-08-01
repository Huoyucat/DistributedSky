package io.github.huoyucat.distributedsky.common;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.UUID;

public final class ProtocolHashes {
    private ProtocolHashes() {
    }

    public static String genesisFrameHash(UUID worldId, String shardId) {
        return new Builder("dsky-frame-genesis-v2")
                .add(worldId)
                .add(shardId)
                .finish();
    }

    public static String requestHash(TickFrameRequest request) {
        Builder hash = new Builder("dsky-tick-request-v3")
                .add(request.requestId())
                .add(request.worldId())
                .add(request.shardId())
                .add(request.workerId())
                .add(request.leaseId())
                .add(request.fenceEpoch())
                .add(request.baseRevision())
                .add(request.tickRange().fromInclusive())
                .add(request.tickRange().toExclusive())
                .add(request.previousFrameHash())
                .add(request.haloHash());
        for (GlobalTickContext context : request.tickContexts()) {
            hash.add(context.shardTick())
                    .add(context.gameTime())
                    .add(context.dayTime())
                    .add(context.raining())
                    .add(context.thundering())
                    .add(context.difficulty())
                    .add(context.gameRulesHash());
        }
        hash.add(request.playerIdentity() == null ? "absent" : "present");
        if (request.playerIdentity() != null) {
            PlayerIdentity identity = request.playerIdentity();
            hash.add(identity.playerId())
                    .add(identity.playerName())
                    .add(identity.sessionNonce())
                    .add(identity.ownershipEpoch());
        }
        hash.add(request.minSeqExpected());
        for (PlayerInput input : request.inputs()) {
            hash.add(input.seq())
                    .add(input.clientSequence())
                    .add(input.inputHash())
                    .add(input.type().name())
                    .add(input.payloadHash())
                    .add(input.payloadLength())
                    .add(input.payloadIndex());
        }
        return hash.finish();
    }

    public static String playerInputHash(
            PlayerIdentity identity, PlayerInput input) {
        return new Builder("dsky-player-input-v3")
                .add(identity.playerId())
                .add(identity.sessionNonce())
                .add(identity.ownershipEpoch())
                .add(input.seq())
                .add(input.clientSequence())
                .add(input.type().name())
                .add(input.payloadHash())
                .add(input.payloadLength())
                .finish();
    }

    public static String playerTransferRequestHash(
            PlayerTransferRequest request) {
        PlayerIdentity player = request.player();
        return new Builder("dsky-player-transfer-request-v3")
                .add(request.transferId())
                .add(request.worldId())
                .add(request.shardId())
                .add(request.workerId())
                .add(request.phase().name())
                .add(player.playerId())
                .add(player.playerName())
                .add(player.sessionNonce())
                .add(player.ownershipEpoch())
                .add(request.lastAppliedSeq())
                .add(request.playerStateHash())
                .add(request.playerPayloadHash())
                .add(request.playerPayloadLength())
                .add(request.playerPayloadIndex())
                .add(request.deadline().toString())
                .finish();
    }

    public static String playerTransferAckHash(PlayerTransferAck ack) {
        return new Builder("dsky-player-transfer-ack-v3")
                .add(ack.transferId())
                .add(ack.phase().name())
                .add(ack.playerId())
                .add(ack.ownershipEpoch())
                .add(ack.accepted())
                .add(ack.lastAppliedSeq())
                .add(ack.playerStateHash())
                .add(ack.playerPayloadHash())
                .add(ack.playerPayloadLength())
                .add(ack.playerPayloadIndex())
                .add(ack.message())
                .add(ack.respondedAt().toString())
                .finish();
    }

    public static String frameHash(TickFrameResult frame) {
        Builder hash = new Builder("dsky-tick-result-v3")
                .add(frame.frameId())
                .add(frame.requestId())
                .add(frame.worldId())
                .add(frame.shardId())
                .add(frame.workerId())
                .add(frame.leaseId())
                .add(frame.fenceEpoch())
                .add(frame.baseRevision())
                .add(frame.tickRange().fromInclusive())
                .add(frame.tickRange().toExclusive())
                .add(frame.previousFrameHash())
                .add(frame.requestHash())
                .add(frame.haloBeforeHash())
                .add(frame.haloAfterHash())
                .add(frame.success());
        for (ComponentDelta component : frame.components()) {
            hash.add(component.key().kind().name())
                    .add(component.key().chunk().x())
                    .add(component.key().chunk().z())
                    .add(component.beforeHash())
                    .add(component.afterHash())
                    .add(component.payloadHash())
                    .add(component.payloadLength())
                    .add(component.payloadIndex())
                    .add(component.absentAfter());
        }
        hash.add(frame.playerStateDelta() == null ? "absent" : "present");
        if (frame.playerStateDelta() != null) {
            PlayerStateDelta delta = frame.playerStateDelta();
            hash.add(delta.playerId())
                    .add(delta.ownershipEpoch())
                    .add(delta.lastAppliedSeq())
                    .add(delta.beforePlayerHash())
                    .add(delta.afterPlayerHash())
                    .add(delta.beforePlayerPayloadHash())
                    .add(delta.afterPlayerPayloadHash())
                    .add(delta.playerPayloadIndex());
            for (long seq : delta.appliedSeqs()) {
                hash.add(seq);
            }
            for (long seq : delta.rejectedSeqs()) {
                hash.add(seq);
            }
        }
        ClientEffectBatch effects = frame.clientEffects();
        hash.add(effects == null ? "absent" : "present");
        if (effects != null) {
            for (ClientEffectBatch.ClientEffect effect : effects.effects()) {
                hash.add(effect.kind())
                        .add(effect.entityUuid() == null ? "absent" : effect.entityUuid().toString())
                        .add(effect.posX())
                        .add(effect.posY())
                        .add(effect.posZ())
                        .add(effect.dataHash())
                        .add(effect.payloadIndex())
                        .add(effect.payloadLength());
            }
        }
        return hash.finish();
    }

    public static String componentSetHash(Collection<SnapshotComponent> components) {
        Builder hash = new Builder("dsky-component-set-v2");
        components.stream().sorted().forEach(component -> hash
                .add(component.key().kind().name())
                .add(component.key().chunk().x())
                .add(component.key().chunk().z())
                .add(component.stateHash()));
        return hash.finish();
    }

    public static String durableBatchHash(DurableBatchManifest manifest) {
        Builder hash = new Builder("dsky-durable-batch-v3")
                .add(manifest.protocolVersion())
                .add(manifest.batchId())
                .add(manifest.worldId())
                .add(manifest.shardId())
                .add(manifest.baseSnapshotId())
                .add(manifest.baseRevision())
                .add(manifest.endRevision())
                .add(manifest.startTick())
                .add(manifest.endTick())
                .add(manifest.previousBatchHash())
                .add(manifest.frames().size());
        for (DurableFrameRef frame : manifest.frames()) {
            hash.add(frame.frameId())
                    .add(frame.stateRevision())
                    .add(frame.tickRange().fromInclusive())
                    .add(frame.tickRange().toExclusive())
                    .add(frame.frameHash())
                    .add(frame.metadataPath())
                    .add(frame.metadataHash())
                    .add(frame.metadataLength())
                    .add(frame.worldPayloads().size());
            for (DurablePayloadRef ref : frame.worldPayloads()) {
                hash.add(ref.relativePath())
                        .add(ref.payloadHash())
                        .add(ref.payloadLength())
                        .add(ref.payloadIndex());
            }
            hash.add(frame.playerPayloads().size());
            for (DurablePayloadRef ref : frame.playerPayloads()) {
                hash.add(ref.relativePath())
                        .add(ref.payloadHash())
                        .add(ref.payloadLength())
                        .add(ref.payloadIndex());
            }
        }
        hash.add(manifest.createdAt().toString());
        return hash.finish();
    }

    public static final class Builder {
        private final MessageDigest digest = SnapshotHash.newDigest();

        public Builder(String domain) {
            add(domain);
        }

        public Builder add(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            digest.update(bytes);
            return this;
        }

        public Builder add(UUID value) {
            return add(value.toString());
        }

        public Builder add(long value) {
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value).array());
            return this;
        }

        public Builder add(int value) {
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
            return this;
        }

        public Builder add(boolean value) {
            digest.update((byte) (value ? 1 : 0));
            return this;
        }

        public String finish() {
            return java.util.HexFormat.of().formatHex(digest.digest());
        }
    }
}
