package io.github.huoyucat.distributedsky.central.mixin;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Reads the already authenticated profile at Fabric's login-query boundary.
 * DistributedSky never trusts the client-supplied username as identity.
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public interface ServerLoginPacketListenerAccessor {
    @Accessor("authenticatedProfile")
    GameProfile distributedSky$getAuthenticatedProfile();
}
