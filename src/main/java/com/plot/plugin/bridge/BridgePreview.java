package com.plot.plugin.bridge;

import com.plot.api.world.GhostBlockOwners;
import com.plot.api.world.IGhostBlockService;
import net.minecraft.util.math.BlockPos;
import java.util.LinkedHashMap;
import java.util.UUID;

/** One publication token per explicit preview request. */
final class BridgePreview {
    private final IGhostBlockService ghosts;
    private UUID token;
    private BridgePlacementPlan plan;

    BridgePreview(IGhostBlockService ghosts) { this.ghosts = ghosts; }

    UUID begin() {
        clear();
        token = UUID.randomUUID();
        return token;
    }

    void publish(BridgePlacementPlan candidate, BridgePlacementPlan.Key current) {
        if (!candidate.isUsableFor(current, token)) throw new IllegalArgumentException("expired");
        var map = new LinkedHashMap<BlockPos, String>();
        for (var write : BridgeBuild.writes(candidate)) map.put(write.pos(), write.blockId());
        ghosts.replaceGhostBlocks(GhostBlockOwners.BRIDGE, map);
        plan = candidate;
    }

    BridgePlacementPlan require(BridgePlacementPlan.Key current) {
        if (plan == null || !plan.isUsableFor(current, token)) {
            clear();
            throw new IllegalArgumentException("expired");
        }
        return plan;
    }

    BridgePlacementPlan current() { return plan; }
    UUID token() { return token; }

    void clear() {
        if (token != null) ghosts.clearGhostBlocks(GhostBlockOwners.BRIDGE);
        token = null;
        plan = null;
    }
}
