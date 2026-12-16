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
        if (!candidate.isUsableFor(current, token)) throw new IllegalArgumentException("expired");
        var ap = candidate.terrain() == null ? null : candidate.terrain().approach();
        var map = new LinkedHashMap<BlockPos, String>();
        var cuts = new ArrayList<BlockPos>();
        for (var write : BridgeBuild.writes(candidate)) {
            BlockPos pos = write.pos();
            boolean isCut = ap != null && !ap.isEmpty()
                && ap.isCut(pos.getX(), pos.getY(), pos.getZ());
            if (isCut || isAirState(write.blockId())) {
                if (isCut) cuts.add(pos.toImmutable());
                continue; // AIR has no solid ghost model — outline only
            }
            map.put(pos, write.blockId());
        }
        // cutKeys is authoritative; include any key missing from writes loop (should not happen)
        if (ap != null && !ap.isEmpty()) {
            for (String k : ap.cutKeys()) {
                BlockPos p = parseKey(k);
                if (p != null && cuts.stream().noneMatch(p::equals)) cuts.add(p);
            }
        }
        ghosts.replaceGhostBlocks(GhostBlockOwners.BRIDGE, map);
        BridgeCutOutlineStore.set(cuts);
        plan = candidate;
    }

    private static boolean isAirState(String state) {
        if (state == null || state.isBlank()) return true;
        String s = state.toLowerCase(java.util.Locale.ROOT);
        return s.equals("minecraft:air") || s.equals("air")
            || s.startsWith("minecraft:cave_air") || s.startsWith("minecraft:void_air");
    }

    private static BlockPos parseKey(String key) {
        if (key == null) return null;
        String[] p = key.split(",");
        if (p.length != 3) return null;
        try {
            return new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
        } catch (NumberFormatException e) {
            return null;
        }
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
