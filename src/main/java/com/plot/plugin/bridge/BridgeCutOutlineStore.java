package com.plot.plugin.bridge;

import net.minecraft.util.math.BlockPos;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Formal excavation clear outlines for world preview (Phase 1.3A.3.2B.3A).
 * Positions come only from formal AIR cut writes in PlacementPlan — never from analysis
 * cache or orphaned cutKeys. Bound to plan key + preview token like Ghost ownership.
 */
public final class BridgeCutOutlineStore {
    private record Session(BridgePlacementPlan.Key key, UUID token, List<BlockPos> positions) {
        Session {
            positions = positions == null || positions.isEmpty() ? List.of() : List.copyOf(positions);
        }
    }

    private static final AtomicReference<Session> CURRENT = new AtomicReference<>(null);

    private BridgeCutOutlineStore() {}

    /** Publish outlines owned by the active preview key/token. */
    static void publish(BridgePlacementPlan.Key key, UUID token, List<BlockPos> positions) {
        if (key == null || token == null) throw new IllegalArgumentException("expired");
        CURRENT.set(new Session(key, token, positions));
    }

    static boolean release(UUID token) {
        Session s = CURRENT.get();
        return s != null && s.token().equals(token) && CURRENT.compareAndSet(s, null);
    }

    static List<BlockPos> forWorld(String dimension, int worldIdentity) {
        Session s = CURRENT.get();
        if (s == null) return List.of();
        var key = s.key();
        if (key.dimension().equals(dimension) && key.session().equals(key.world() + "/" + worldIdentity))
            return s.positions();
        CURRENT.compareAndSet(s, null);
        return List.of();
    }
    public static List<BlockPos> current() {
        Session s = CURRENT.get();
        return s == null ? List.of() : s.positions();
    }

    public static boolean ownedBy(BridgePlacementPlan.Key key, UUID token) {
        Session s = CURRENT.get();
        return s != null && s.key().equals(key) && s.token().equals(token);
    }

    /** Clear when key/token no longer matches active preview ownership. */
    public static void clearIfNot(BridgePlacementPlan.Key key, UUID token) {
        Session s = CURRENT.get();
        if (s == null) return;
        if (key == null || token == null || !s.key().equals(key) || !s.token().equals(token))
            CURRENT.compareAndSet(s, null);
    }
}
