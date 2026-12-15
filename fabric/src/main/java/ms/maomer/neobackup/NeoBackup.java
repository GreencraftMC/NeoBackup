package ms.maomer.neobackup;

import ms.maomer.neobackup.backup.BackupScheduler;
import ms.maomer.neobackup.command.NeoBackupCommand;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class NeoBackup implements DedicatedServerModInitializer {
    private static final Logger LOGGER = LogManager.getLogger("NeoBackup");
    private static NeoBackup instance;

    private FabricConfigLoader configLoader;
    private volatile BackupScheduler scheduler;

    @Override
    public void onInitializeServer() {
        instance = this;
        LOGGER.info("NeoBackup mod initializing...");

        configLoader = new FabricConfigLoader();

        ServerLifecycleEvents.SERVER_STARTING.register(this::onServerStarting);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStopping);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            BackupScheduler current = scheduler;
            if (current != null) {
                current.playerJoined();
            }
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> {
            LOGGER.info("Registering NeoBackup commands");
            NeoBackupCommand.register(dispatcher);
        });
    }

    public static NeoBackup getInstance() {
        return instance;
    }

    public BackupScheduler getScheduler() {
        return scheduler;
    }

    private void onServerStarting(MinecraftServer server) {
        LOGGER.info("Server starting, initializing backup scheduler");
        try {
            FabricServerBridge bridge = new FabricServerBridge(server);
            BackupScheduler newScheduler = new BackupScheduler(bridge, configLoader);
            newScheduler.init();
            scheduler = newScheduler;
        } catch (Exception e) {
            LOGGER.error("[NeoBackup] Failed to initialize backup scheduler: " + e.getMessage(), e);
            scheduler = null;
        }
    }

    private void onServerStopping(MinecraftServer server) {
        LOGGER.info("Server stopping, shutting down backup scheduler");
        BackupScheduler current = scheduler;
        scheduler = null;
        if (current != null) {
            try {
                current.shutdown();
            } catch (Exception e) {
                LOGGER.error("[NeoBackup] Failed to shut down backup scheduler: " + e.getMessage(), e);
            }
        }
    }
}
