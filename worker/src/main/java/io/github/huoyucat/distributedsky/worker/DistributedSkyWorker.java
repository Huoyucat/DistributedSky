package io.github.huoyucat.distributedsky.worker;

import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DistributedSkyWorker implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("DistributedSky Worker");
    private static volatile WorkerController controller;

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                controller = WorkerController.start(server, WorkerBootstrap.context());
            } catch (Exception exception) {
                LOGGER.error(
                        "[DistributedSky Worker] Controller startup failed; server will stop",
                        exception);
                WorkerGuard.setPhase(WorkerGuard.Phase.FAILED);
                server.halt(false);
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            WorkerController current = controller;
            if (current != null) {
                current.tick();
            }
        });
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            WorkerController current = controller;
            if (current != null) {
                current.beforeTick();
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            WorkerController current = controller;
            controller = null;
            if (current != null) {
                current.close();
            }
            WorkerGuard.setPhase(WorkerGuard.Phase.IDLE);
        });
        LOGGER.info("[DistributedSky Worker] Mod {} initialized", ProtocolConstants.VERSION);
    }
}
