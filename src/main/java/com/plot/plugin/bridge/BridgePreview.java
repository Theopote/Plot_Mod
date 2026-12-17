package com.plot.plugin.bridge;

import com.plot.api.world.GhostBlockOwners;
import com.plot.api.world.IGhostBlockService;
import net.minecraft.util.math.BlockPos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
        if (!candidate.isUsableForPreview(current, token)) throw new IllegalArgumentException("expired");
        var ap = candidate.terrain() == null ? null : candidate.terrain().approach();
        BridgeApproachPlanner.assertCutPlanConsistency(ap, candidate.writes());
        var map = new LinkedHashMap<BlockPos, String>();
        var cuts = new ArrayList<BlockPos>();
        for (var write : BridgeBuild.writes(candidate)) {
            BlockPos pos = write.pos();
            boolean isCut = ap != null && !ap.isEmpty()
                && ap.isCut(pos.getX(), pos.getY(), pos.getZ());
            if (isCut) {
                // Outlines come only from formal AIR cut writes — no cutKey compensation.
                if (!isAirState(write.blockId()))
                    throw new IllegalArgumentException("cut_plan_inconsistent");
                cuts.add(pos.toImmutable());
                continue;
            }
            if (isAirState(write.blockId()))
                throw new IllegalArgumentException("cut_plan_inconsistent");
            map.put(pos, write.blockId());
        }
        ghosts.replaceGhostBlocks(GhostBlockOwners.BRIDGE, map);
        BridgeCutOutlineStore.publish(current, token, cuts);
        plan = candidate;
    }

    private static boolean isAirState(String state) {
        if (state == null || state.isBlank()) return true;
        String s = state.toLowerCase(java.util.Locale.ROOT);
        return s.equals("minecraft:air") || s.equals("air")
            || s.startsWith("minecraft:cave_air") || s.startsWith("minecraft:void_air");
    }

    BridgePlacementPlan require(BridgePlacementPlan.Key current) {
        if (plan == null || !plan.isUsableForPreview(current, token)) {
            clear();
            throw new IllegalArgumentException("expired");
        }
        return plan;
    }

    BridgePlacementPlan current() { return plan; }
    UUID token() { return token; }

    /** Package-visible cut outline positions for tests (same as store). */
    List<BlockPos> cutOutlines() {
        return BridgeCutOutlineStore.current();
    }

    void clear() {
        if (token != null) ghosts.clearGhostBlocks(GhostBlockOwners.BRIDGE);
        BridgeCutOutlineStore.clear();
        token = null;
        plan = null;
    }
}
