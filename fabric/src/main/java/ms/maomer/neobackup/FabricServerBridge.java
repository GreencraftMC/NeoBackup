package ms.maomer.neobackup;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;

public class FabricServerBridge implements ServerBridge {

    private final MinecraftServer server;

    public FabricServerBridge(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public Path worldsRootPath() {
        return server.getWorldPath(LevelResource.ROOT);
    }

    @Override
    public void saveAll() {
        server.saveEverything(true, true, true);
    }

    @Override
    public void executeOnMainThread(Runnable task) {
        server.executeIfPossible(task);
    }
}
