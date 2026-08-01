package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.minecraft.PlayerStateCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.UUID;

/**
 * Serializes the authoritative player state directly from the live
 * ServerPlayer. It never asks vanilla to save the Worker world or player file.
 */
public final class VirtualPlayerStateCodec {
    private VirtualPlayerStateCodec() {
    }

    public static EncodedPlayerState encode(
            MinecraftServer server,
            ServerPlayer player,
            UUID menuSessionId) throws IOException {
        PlayerStateCodec.EncodedPlayerState encoded =
                PlayerStateCodec.encode(server, player, menuSessionId);
        return new EncodedPlayerState(
                encoded.payload(),
                encoded.stateHash(),
                encoded.payloadHash());
    }

}
