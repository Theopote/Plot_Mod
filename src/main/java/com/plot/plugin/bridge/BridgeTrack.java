package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.BridgeSupports.*;
import java.util.*;
import net.minecraft.util.math.BlockPos;

/** Single isolated normal rail line. Never enables rail as a general material. */
final class BridgeTrack {
    private BridgeTrack() {}

    static String target(boolean alongX) {
        return "minecraft:rail[shape=" + (alongX ? "east_west" : "north_south") + ",waterlogged=false]";
    }

    static void append(Design d, BridgeCrossSection.Partition partition, Land site,
                       List<Write> writes, Map<Write, Role> roles, ProbeBudget budget) {
        var cross = d.section().crossSection();
        var a = d.alignment();
        boolean alongX = a.z1() == a.z2();
        int center = cross.width() / 2;
        if (d.profile() != null || a.shape() != null || (!alongX && a.x1() != a.x2())
                || a.length() < 3 || cross.width() < 5 || cross.width() % 2 == 0
                || d.section().structure() != Structure.BEAM_SLAB || BridgeApproach.active(d))
            throw new IllegalArgumentException("track_path");
        var line = new TreeMap<Integer, Write>();
        for (var w : writes) {
            if (roles.get(w) != Role.DECK_SURFACE) continue;
            double offset = partition.offset(w.x(), w.z());
            if (offset < center || offset >= center + 1) continue;
            if (cross.bands().get(partition.index(w.x(), w.z())).kind() != BridgeCrossSection.Kind.TRAVEL
                    || line.put(alongX ? w.x() : w.z(), w) != null)
                throw new IllegalArgumentException("track_path");
        }
        if (line.size() < 3 || line.lastKey() - line.firstKey() + 1 != line.size())
            throw new IllegalArgumentException("track_path");
        if (writes.size() + line.size() > SlabPlanner.MAX_WRITES) throw new IllegalArgumentException("budget");
        var first = line.firstEntry().getValue();
        for (var w : line.values()) {
            if (w.y() != first.y() || (alongX ? w.z() != first.z() : w.x() != first.x()))
                throw new IllegalArgumentException("track_path");
            var c = new Cell(w.x(), w.z());
            int y = w.y() + 1;
            site.checkColumn(c.x(), c.z(), y, y + 1);
            for (var n : neighbors(new BlockPos(w.x(), y, w.z()))) {
                var cell = new Cell(n.getX(), n.getZ());
                budget.read(cell);
                var s = site.probe(cell, n.getY());
                if (s.kind() == Kind.UNAVAILABLE) throw new Problem("chunk", cell);
                if (s.kind() != Kind.AIR) throw new Problem("clearance", cell);
            }
            var rail = new Write(w.x(), y, w.z(), target(alongX));
            writes.add(rail);
            roles.put(rail, Role.TRACK);
        }
    }

    // Rails can connect one level above or below in any cardinal direction.
    private static List<BlockPos> neighbors(BlockPos p) {
        var result = new ArrayList<BlockPos>(12);
        for (var c : List.of(p.north(), p.south(), p.east(), p.west())) {
            result.add(c.down());
            result.add(c);
            result.add(c.up());
        }
        return result;
    }

    static boolean isolated(BridgeSite site, BlockPos pos, Map<BlockPos, String> tracks) {
        for (var n : neighbors(pos)) {
            String current = site.observe(n);
            if (current == null) return false;
            if (current.equals(tracks.get(n)) || current.equals("minecraft:air")) continue;
            if (n.getY() == pos.getY() - 1 && site.baseline(n) != null) continue;
            return false;
        }
        return true;
    }
}
