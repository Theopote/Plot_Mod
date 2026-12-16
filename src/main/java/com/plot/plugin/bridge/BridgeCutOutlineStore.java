package com.plot.plugin.bridge;

import net.minecraft.util.math.BlockPos;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Formal excavation clear outlines for world preview (Phase 1.3A.3.2B.2).
 * Positions come only from PlacementPlan approach cutKeys — never from analysis cache.
 */
public final class BridgeCutOutlineStore {
    private static final AtomicReference<List<BlockPos>> CURRENT =
        new AtomicReference<>(List.of());

    private BridgeCutOutlineStore() {}

    public static void set(List<BlockPos> positions) {
        CURRENT.set(positions == null || positions.isEmpty() ? List.of() : List.copyOf(positions));
    }

    public static void clear() {
        CURRENT.set(List.of());
    }

    public static List<BlockPos> current() {
        return CURRENT.get();
    }
}
