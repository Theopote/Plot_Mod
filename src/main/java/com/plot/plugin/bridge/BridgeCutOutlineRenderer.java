package com.plot.plugin.bridge;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.debug.DebugRenderer;
import net.minecraft.client.render.state.CameraRenderState;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.List;

/**
 * Semi-transparent boxes for formal approach cutKeys. Does not mutate the world.
 */
public final class BridgeCutOutlineRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/BridgeCutOutline");
    private static volatile boolean initialized;
    private static final int MAX_PER_FRAME = 8_192;
    private static final double MAX_RENDER_DIST_SQ = 192.0 * 192.0;
    private static BufferAllocator sharedAllocator;
    /** ImGui-ish excav unsafe red in linear RGB. */
    private static final float R = 1.0f, G = 0.30f, B = 0.25f, A = 0.45f;

    private BridgeCutOutlineRenderer() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        WorldRenderEvents.BEFORE_DEBUG_RENDER.register(BridgeCutOutlineRenderer::render);
        LOGGER.info("BridgeCutOutlineRenderer registered");
    }

    private static void render(WorldRenderContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.player == null) return;
        List<BlockPos> cuts = BridgeCutOutlineStore.forWorld(client.world.getRegistryKey().getValue().toString(),
            System.identityHashCode(client.world));
        if (cuts.isEmpty()) return;
        MatrixStack matrices = context.matrices();
        if (matrices == null) return;
        Vec3d camera = cameraPos(context, client);
        try {
            if (sharedAllocator == null) {
                sharedAllocator = new BufferAllocator(16384);
            }
            VertexConsumerProvider.Immediate consumers = VertexConsumerProvider.immediate(sharedAllocator);
            matrices.push();
            try {
                matrices.translate(-camera.x, -camera.y, -camera.z);
                int n = 0;
                for (BlockPos pos : cuts) {
                    if (pos == null) continue;
                    double x = pos.getX(), y = pos.getY(), z = pos.getZ();
                    double dx = x + 0.5 - camera.x;
                    double dy = y + 0.5 - camera.y;
                    double dz = z + 0.5 - camera.z;
                    if (dx * dx + dy * dy + dz * dz > MAX_RENDER_DIST_SQ) continue;
                    DebugRenderer.drawBox(matrices, consumers,
                        x, y, z, x + 1, y + 1, z + 1, R, G, B, A);
                    if (++n >= MAX_PER_FRAME) break;
                }
                consumers.draw();
            } finally {
                matrices.pop();
                sharedAllocator.clear();
            }
        } catch (Throwable t) {
            LOGGER.debug("Bridge cut outline render skipped: {}", t.toString());
        }
    }

    private static Vec3d cameraPos(WorldRenderContext context, MinecraftClient client) {
        try {
            var worldState = context.worldState();
            if (worldState != null) {
                CameraRenderState camera = worldState.cameraRenderState;
                if (camera != null && camera.initialized && camera.pos != null)
                    return camera.pos;
            }
        } catch (Exception ignored) {}
        return new Vec3d(client.player.getX(), client.player.getY(), client.player.getZ());
    }
}
