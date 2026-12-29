package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.api.world.IBlockPlacementService.ExecutionResult;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Expected world image for one plan, retained across partial undo/redo.
 * A scheduler acknowledgement is the only event that advances a changed position. */
final class BridgeWriteLedger {
    private final Map<BlockPos, String> expected = new HashMap<>();
    private final Set<BlockPos> uncertain = new HashSet<>();
    private final Map<BlockPos, String> dispatched = new HashMap<>();
    private final Map<BlockPos, Set<BlockPos>> dependencies = new HashMap<>();

    BridgeWriteLedger(BridgePlacementPlan plan, List<BlockWrite> writes, BridgeBuild.Access access) {
        var terrain = plan.terrain();
        var ap = terrain.approach();
        for (var col : ap.cutColumns()) {
            var c = col.cell();
            witness(new BlockPos(c.x(), col.surfaceY(), c.z()), col.surfaceBaseline());
            witness(new BlockPos(c.x(), col.foundationY(), c.z()), col.foundationBaseline());
            for (var v : col.clears()) witness(new BlockPos(v.x(), v.y(), v.z()), v.state());
            for (var n : col.neighborBaselines())
                witness(new BlockPos(n.x(), n.y(), n.z()), n.state().isEmpty() ? "minecraft:air" : n.state());
            var scope = new HashSet<BlockPos>();
            for (int y = col.foundationY(); y <= col.groundY(); y++)
                scope.add(new BlockPos(c.x(), y, c.z()));
            for (var n : col.neighborBaselines()) scope.add(new BlockPos(n.x(), n.y(), n.z()));
            for (int y = col.surfaceY(); y <= col.groundY(); y++)
                dependencies.put(new BlockPos(c.x(), y, c.z()), scope);
        }
        terrain.ground().forEach((c, g) -> witness(new BlockPos(c.x(), g.y(), c.z()), g.state()));
        if (terrain.abutments() != null)
            terrain.abutments().ground().forEach((c, g) -> witness(new BlockPos(c.x(), g.y(), c.z()), g.state()));
        ap.ground().forEach((c, g) -> witness(new BlockPos(c.x(), g.y(), c.z()), g.state()));
        ap.walkY().forEach((c, walk) -> {
            for (int i = 0; i < BridgeApproachAnalysis.CLEARANCE; i++) {
                if (!ap.isCut(c.x(), walk + i, c.z()))
                    witness(new BlockPos(c.x(), walk + i, c.z()), "minecraft:air");
            }
        });
        for (var w : writes) witness(w.pos(), access.before(w.pos()));
        if (!matches(access)) throw new IllegalStateException("terrain_changed");
    }

    static String normalizeAir(String state) {
        if ("minecraft:cave_air".equals(state) || "minecraft:void_air".equals(state)) {
            return "minecraft:air";
        }
        return state;
    }

    private void witness(BlockPos pos, String state) {
        String normalized = normalizeAir(state);
        if (normalized == null || normalized.isBlank()
                || !normalized.equals(expected.computeIfAbsent(pos, p -> normalized)))
            throw new IllegalStateException("terrain_changed");
    }

    boolean accepts(BlockPos pos, String baseline) {
        String normalized = normalizeAir(baseline);
        return normalized != null && !uncertain.contains(pos) && normalized.equals(expected.get(pos));
    }

    boolean dispatch(BlockWrite write, String baseline, BridgeBuild.Access access) {
        if (!accepts(write.pos(), baseline) || dispatched.containsKey(write.pos())) return false;
        for (BlockPos pos : dependencies.getOrDefault(write.pos(), Set.of())) {
            String current = normalizeAir(access.before(pos));
            // Same-batch siblings may still be in flight. They cannot unlock a later wave.
            if (current == null || !(accepts(pos, current) || current.equals(dispatched.get(pos)))) return false;
        }
        String normBase = normalizeAir(baseline);
        String normTarget = normalizeAir(write.blockId());
        if (!normBase.equals(normTarget)) dispatched.put(write.pos(), normTarget);
        return true;
    }

    boolean matches(BridgeBuild.Access access) {
        if (!uncertain.isEmpty()) return false;
        for (var entry : expected.entrySet())
            if (!entry.getValue().equals(normalizeAir(access.before(entry.getKey())))) return false;
        return true;
    }

    boolean acknowledge(List<BlockWrite> wave, ExecutionResult done) {
        var captured = done.capturedBaselinesAtWriteTime();
        dispatched.clear();
        for (int i : done.unconfirmedIndices()) uncertain.add(wave.get(i).pos());
        boolean valid = done.successfulWriteIndices().size() == done.success();
        for (int i : done.successfulWriteIndices()) {
            var w = wave.get(i);
            if (i >= captured.size() || !accepts(w.pos(), captured.get(i))) {
                uncertain.add(w.pos());
                valid = false;
            } else {
                expected.put(w.pos(), normalizeAir(w.blockId()));
            }
        }
        // No-op entries never advance the image. On full completion every target must be accounted for.
        return valid && uncertain.isEmpty() && done.isFullSuccess()
            && wave.stream().allMatch(w -> accepts(w.pos(), w.blockId()));
    }
}
