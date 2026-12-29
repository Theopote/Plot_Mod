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
    private static final java.util.Map<IGhostBlockService, UUID> ACTIVE =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private final IGhostBlockService ghosts;
    private UUID token;
    private BridgePlacementPlan plan;

    BridgePreview(IGhostBlockService ghosts) { this.ghosts = ghosts; }

    UUID begin() {
        clear();
        token = UUID.randomUUID();
        UUID old = ACTIVE.put(ghosts, token);
        if (old != null) {
            BridgeCutOutlineStore.release(old);
            ghosts.clearGhostBlocks(GhostBlockOwners.BRIDGE);
        }
        return token;
    }

    void publish(BridgePlacementPlan candidate, BridgePlacementPlan.Key current) {
        if (token == null || !token.equals(ACTIVE.get(ghosts)) || !candidate.isUsableForPreview(current, token)) throw new IllegalArgumentException("expired");
        var ap = candidate.terrain() == null ? null : candidate.terrain().approach();
        BridgeApproachPlanner.assertCutPlanConsistency(ap, candidate.writes(), !candidate.roles().isEmpty());
        var map = new LinkedHashMap<BlockPos, String>();
        var cuts = new ArrayList<BlockPos>();
        var planWrites = candidate.writes();
        var roles = candidate.roles();
        for (int i = 0; i < planWrites.size(); i++) {
            var pw = planWrites.get(i);
            BlockPos pos = new BlockPos(pw.x(), pw.y(), pw.z());
            boolean isApproachCut = ap != null && !ap.isEmpty()
                && ap.isCut(pw.x(), pw.y(), pw.z());
            boolean isClearanceCut = roles.get(pw) == BridgeProject.Role.APPROACH_CUT;
            if (isApproachCut || isClearanceCut) {
                // Outlines come only from formal AIR cut/clearance writes — no cutKey compensation.
                if (!isAirState(pw.state()))
                    throw new IllegalArgumentException("cut_plan_inconsistent");
                cuts.add(pos.toImmutable());
                continue;
            }
            if (isAirState(pw.state()))
                throw new IllegalArgumentException("cut_plan_inconsistent");
            map.put(pos, pw.state());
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
        if (plan == null || !token.equals(ACTIVE.get(ghosts)) || !plan.isUsableForPreview(current, token)) {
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
        if (token != null && ACTIVE.remove(ghosts, token)) ghosts.clearGhostBlocks(GhostBlockOwners.BRIDGE);
        BridgeCutOutlineStore.release(token);
        token = null;
        plan = null;
    }
}
