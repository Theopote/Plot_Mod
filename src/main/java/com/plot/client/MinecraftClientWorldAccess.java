package com.plot.client;

import com.plot.api.world.IClientWorldAccess;
import com.plot.api.world.IIntegratedServerScheduler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * 基于 {@link MinecraftClient} 的 {@link IClientWorldAccess} 实现；仅客户端组合根持有。
 */
public final class MinecraftClientWorldAccess implements IClientWorldAccess {
    public static final MinecraftClientWorldAccess INSTANCE = new MinecraftClientWorldAccess();
    /** TCC03: 客户端连接/断开/重连世代，统一地形预取、纵断面与建造预览的世界会话身份。 */
    private static final java.util.concurrent.atomic.AtomicLong CONNECTION_EPOCH =
        new java.util.concurrent.atomic.AtomicLong(1L);

    private MinecraftClientWorldAccess() {
    }

    /** TCC03: 客户端加入或断开服务器/本地世界时调用，递增连接世代并重置走廊地形预取。 */
    public static void onClientConnectionBoundary() {
        CONNECTION_EPOCH.incrementAndGet();
        com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
    }

    @Override
    public @Nullable World currentWorld() {
        MinecraftClient client = MinecraftClient.getInstance();
        return client != null ? client.world : null;
    }

    @Override
    public String worldSessionKey() {
        World world = currentWorld();
        if (world == null || world.getRegistryKey() == null) {
            return "";
        }
        String dimension = world.getRegistryKey().getValue().toString();
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return dimension;
        }
        MinecraftServer integrated = client.getServer();
        String suffix = "#c" + CONNECTION_EPOCH.get();
        if (integrated != null && integrated.getSaveProperties() != null) {
            String levelName = integrated.getSaveProperties().getLevelName();
            if (levelName == null || levelName.isBlank()) {
                levelName = "unnamed";
            }
            return dimension + "|save:" + levelName + suffix;
        }
        ServerInfo remote = client.getCurrentServerEntry();
        if (remote != null && remote.address != null && !remote.address.isBlank()) {
            return dimension + "|remote:" + remote.address + suffix;
        }
        return dimension + suffix;
    }

    @Override
    public boolean runOnIntegratedServer(Consumer<IIntegratedServerScheduler> task) {
        if (task == null) {
            return false;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null) {
            return false;
        }
        MinecraftServer server = client.getServer();
        if (server == null) {
            return false;
        }
        IIntegratedServerScheduler scheduler = new MinecraftServerScheduler(server);
        server.execute(() -> task.accept(scheduler));
        return true;
    }

    private static final class MinecraftServerScheduler implements IIntegratedServerScheduler {
        private final MinecraftServer server;

        private MinecraftServerScheduler(MinecraftServer server) {
            this.server = server;
        }

        @Override
        public @Nullable ServerWorld getWorld(RegistryKey<World> worldKey) {
            return server.getWorld(worldKey);
        }

        @Override
        public void execute(Runnable task) {
            if (task != null) {
                server.execute(task);
            }
        }
    }
}
