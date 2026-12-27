package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView.Cell;
import com.plot.api.world.RoadSectionView.Position;
import com.plot.plugin.bridge.BridgeRoadImport.Boundary;
import java.util.HashSet;
import java.util.Map;

/** Reconcile the two writer inputs without creating a command or granting write authority. */
record BridgeRoadAudit(int roadWrites, int bridgeWrites, int sharedSurfaces) {
    static BridgeRoadAudit verify(BridgePlacementPlan plan, Map<Position, Cell> full,
                                  BridgeRoadImport.Partition split, BridgeRoadCandidates pair,
                                  BridgeRoadCandidates.Recheck check) {
        require(plan.importOnly() && plan.isUsableForPreview(plan.key(), plan.job())
            && plan.hasConstructionEvidence() && !plan.hasFormalCuts()
            && pair.duplicates().isEmpty() && pair.unresolved().isEmpty()
            && pair.heldOutside().isEmpty() && check.omittedClears().equals(pair.protectedWrites())
            && check.observed().air() == pair.protectedWrites().size()
            && check.observed().occupied() == 0 && check.observed().unknown() == 0);
        var road = new HashSet<Position>();
        var bridge = new HashSet<Position>();
        var original = new HashSet<Position>();
        for (var entry : full.entrySet()) {
            var p = entry.getKey();
            var cell = entry.getValue();
            if (cell.target() == null) continue;
            original.add(p);
            if (split.cells().get(p) == Boundary.SHARED) {
                require(cell.equals(pair.sharedPavement().get(p)));
                continue;
            }
            if (pair.excludedSubgrade().containsKey(p)) {
                require(cell.equals(pair.excludedSubgrade().get(p)) && pair.bridge().containsKey(p));
                continue;
            }
            require(cell.equals(pair.road().get(p)));
            if (!check.omittedClears().contains(p)) road.add(p);
        }
        require(road.size() + check.omittedClears().size() == pair.road().size());
        for (var write : BridgeBuild.writes(plan)) {
            var pos = write.pos();
            var p = new Position(pos.getX(), pos.getY(), pos.getZ());
            require(original.add(p) || split.cells().get(p) == Boundary.SHARED
                || split.cells().get(p) == Boundary.END_SHARED || pair.excludedSubgrade().containsKey(p)
                || pair.clippedBody().containsKey(p));
            if (split.cells().get(p) == Boundary.END_SHARED) {
                require(road.contains(p) && write.blockId().equals(full.get(p).target()));
                continue;
            }
            if (pair.clippedBody().containsKey(p)) {
                require(write.blockId().equals(pair.clippedBody().get(p).state()));
                continue;
            }
            var retained = pair.bridge().get(p);
            require(retained != null && write.blockId().equals(retained.state())
                && !road.contains(p) && !check.omittedClears().contains(p) && bridge.add(p));
        }
        require(bridge.size() == pair.bridge().size());
        for (var entry : split.cells().entrySet()) {
            var p = entry.getKey();
            switch (entry.getValue()) {
                case SHARED -> require(bridge.contains(p) && full.get(p) != null
                    && pair.bridge().get(p).state().equals(full.get(p).target()));
                case END_SHARED -> require(road.contains(p));
                case DECK_EXTRA -> require(bridge.contains(p));
                default -> throw new IllegalArgumentException("road_source");
            }
        }
        original.removeAll(road);
        original.removeAll(bridge);
        original.removeAll(pair.clippedBody().keySet());
        require(original.equals(check.omittedClears()));
        return new BridgeRoadAudit(road.size(), bridge.size(), split.count(Boundary.SHARED));
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("road_source");
    }
}
