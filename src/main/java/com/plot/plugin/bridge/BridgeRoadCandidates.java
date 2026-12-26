package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import com.plot.api.world.RoadSectionView.Cell;
import com.plot.api.world.RoadSectionView.Column;
import com.plot.api.world.RoadSectionView.Position;
import com.plot.plugin.bridge.BridgeProject.Role;
import com.plot.plugin.bridge.BridgeRoadImport.Boundary;
import java.util.*;

/** Non-executable projections of the two plans. Unproven writes stay visible as conflicts. */
record BridgeRoadCandidates(Map<Position, Cell> road, Map<Position, BridgePlacementPlan.Write> bridge,
                            Map<Position, BridgePlacementPlan.Write> heldOutside,
                            Map<Position, BridgePlacementPlan.Write> clippedBody,
                            Map<Position, Cell> excludedSubgrade,
                            Map<Position, Cell> sharedPavement,
                            Set<Position> duplicates, Set<Position> protectedWrites,
                            Set<Position> unresolved, Map<RoadSectionView.Clearance, Integer> clearCounts, Position firstConflict) {
    private static final Set<String> SURFACE_LAYERS = Set.of("ROAD", "SHOULDER", "SIDEWALK", "BIKE_LANE", "MEDIAN");
    private static final Set<String> AIR = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air", "air");
    BridgeRoadCandidates {
        road = Map.copyOf(road);
        bridge = Map.copyOf(bridge);
        heldOutside = Map.copyOf(heldOutside);
        clippedBody = Map.copyOf(clippedBody);
        excludedSubgrade = Map.copyOf(excludedSubgrade);
        sharedPavement = Map.copyOf(sharedPavement);
        duplicates = Set.copyOf(duplicates);
        protectedWrites = Set.copyOf(protectedWrites);
        unresolved = Set.copyOf(unresolved);
        clearCounts = Map.copyOf(clearCounts);
    }

    int protectedClears() {
        return clearCounts.values().stream().mapToInt(Integer::intValue).sum();
    }

    enum Occupancy { AIR, OCCUPIED, UNKNOWN }
    record Survey(int air, int occupied, int unknown, Position firstBlocked) {}

    /** Read-only rehearsal. No excluded clear is ever handed to either writer. */
    record Recheck(Survey observed, Set<Position> omittedClears) {
        Recheck { omittedClears = Set.copyOf(omittedClears); }
    }

    Recheck recheck(java.util.function.Function<Position, Occupancy> read,
                    java.util.function.BooleanSupplier current) {
        if (!current.getAsBoolean()) throw new IllegalArgumentException("road_source");
        var observed = survey(read);
        if (!current.getAsBoolean()) throw new IllegalArgumentException("road_source");
        // All or nothing. In particular, air at a bridge write is not a free clearance column.
        if (observed.air() != protectedWrites.size() || !duplicates.isEmpty() || !heldOutside.isEmpty()
                || !unresolved.isEmpty() || !Collections.disjoint(protectedWrites, bridge.keySet()))
            return new Recheck(observed, Set.of());
        return new Recheck(observed, protectedWrites);
    }

    // A point-in-time diagnostic only. Neither air nor a failed read removes a protected write.
    Survey survey(java.util.function.Function<Position, Occupancy> read) {
        var targets = protectedWrites.stream().filter(p -> AIR.contains(road.get(p).target()))
            .sorted(Comparator.comparingInt(Position::x).thenComparingInt(Position::y)
                .thenComparingInt(Position::z)).toList();
        if (targets.size() > 4096) return new Survey(0, 0, targets.size(), targets.getFirst());
        int air = 0, occupied = 0;
        Position first = null;
        for (var p : targets) {
            var state = read.apply(p);
            if (state == Occupancy.AIR) air++;
            else {
                if (first == null) first = p;
                if (state == Occupancy.OCCUPIED) occupied++;
            }
        }
        return new Survey(air, occupied, targets.size() - air - occupied, first);
    }

    static BridgeRoadCandidates derive(RoadSectionView source, BridgePlacementPlan plan,
                                       BridgeRoadImport.Partition split, Map<Position, Cell> full,
                                       Map<Position, Cell> inspected) {
        if (!plan.importOnly()) throw new IllegalArgumentException("road_source");
        var road = new HashMap<Position, Cell>();
        var shared = new HashMap<Position, Cell>();
        var bridge = new HashMap<Position, BridgePlacementPlan.Write>();
        var held = new HashMap<Position, BridgePlacementPlan.Write>();
        var retainedEnds = new HashSet<Position>();
        var deck = new HashMap<Column, Integer>();
        var unresolved = new HashSet<Position>();
        for (var entry : full.entrySet()) {
            var p = entry.getKey();
            var cell = entry.getValue();
            if (cell.target() != null) road.put(p, cell);
            if (source.road().equals(cell.surfaceRoad()) && Boolean.TRUE.equals(BridgeRoadImport.inSlice(source, p))
                    && !split.cells().containsKey(p)) throw new IllegalArgumentException("road_source");
        }
        for (var entry : split.cells().entrySet()) {
            var p = entry.getKey();
            var kind = entry.getValue();
            if (kind == Boundary.ROAD_ONLY || kind == Boundary.END_EXTRA || kind == Boundary.HEIGHT_MISMATCH)
                unresolved.add(p);
            if (kind == Boundary.ROAD_ONLY && (!full.containsKey(p)
                    || !source.road().equals(full.get(p).surfaceRoad()))) throw new IllegalArgumentException("road_source");
        }
        for (var write : plan.writes()) {
            var p = new Position(write.x(), write.y(), write.z());
            var cell = full.get(p);
            if (!Objects.equals(cell, inspected.get(p))) throw new IllegalArgumentException("road_source");
            var role = plan.roles().get(write);
            if (role == Role.DECK_SURFACE) {
                var kind = split.cells().get(p);
                if (kind == null) throw new IllegalArgumentException("road_source");
                if (kind == Boundary.SHARED || kind == Boundary.END_SHARED) {
                    // Never discard markings, clears, foreign layers or different states by XYZ alone.
                    if (!identicalSurface(source, cell, write.state())) unresolved.add(p);
                    else if (kind == Boundary.END_SHARED) {
                        if (!Boolean.FALSE.equals(BridgeRoadImport.inSlice(source, p)))
                            throw new IllegalArgumentException("road_source");
                        retainedEnds.add(p);
                        continue;
                    }
                    else shared.put(p, road.remove(p));
                }
                if (kind == Boundary.END_EXTRA || kind == Boundary.END_SHARED) {
                    held.put(p, write);
                    continue;
                }
                if (deck.put(p.column(), p.y()) != null) unresolved.add(p);
            } else if (!Boolean.TRUE.equals(BridgeRoadImport.inSlice(source, p))) {
                held.put(p, write);
                continue;
            }
            bridge.put(p, write);
        }
        // Clip only contiguous slab beneath an identical road-owned end surface.
        // Keep the excluded writes for audit. Never trim girders, supports or gaps.
        var clipped = new HashMap<Position, BridgePlacementPlan.Write>();
        for (var end : retainedEnds) {
            for (int y = end.y(); y > Integer.MIN_VALUE; ) {
                var p = new Position(end.x(), --y, end.z());
                var body = held.get(p);
                var lower = full.get(p);
                if (body == null || plan.roles().get(body) != Role.DECK_BODY) break;
                if (lower != null && (lower.surfaceRoad() != null || lower.expectedLayer() != null
                        || lower.expectedMaterial() != null)) break;
                clipped.put(p, held.remove(p));
            }
        }
        var excluded = new HashMap<Position, Cell>();
        for (var entry : bridge.entrySet()) {
            var p = entry.getKey();
            var cell = road.get(p);
            if (cell == null || plan.roles().get(entry.getValue()) != Role.DECK_BODY
                    || !source.edge().equals(cell.matchedEdge()) || !"SUBGRADE".equals(cell.role())
                    || AIR.contains(cell.target()) || cell.clearance() != RoadSectionView.Clearance.UNKNOWN
                    || cell.expectedMaterial() != null || cell.expectedLayer() != null || cell.surfaceRoad() != null) continue;
            var y = deck.get(p.column());
            if (y == null || y - 1 != p.y()) continue;
            var top = new Position(p.x(), y, p.z());
            if (split.cells().get(top) == Boundary.SHARED && !road.containsKey(top) && !unresolved.contains(top))
                excluded.put(p, road.remove(p));
        }
        var duplicates = new HashSet<>(road.keySet());
        duplicates.retainAll(bridge.keySet());
        var protectedWrites = new HashSet<Position>();
        for (var p : road.keySet()) {
            var top = deck.get(p.column());
            // Do not suppress a lower crossing, fill or excavation without provenance.
            if (top != null && p.y() != top && p.y() <= top + BridgeApproachAnalysis.CLEARANCE)
                protectedWrites.add(p);
        }
        var clears = new EnumMap<RoadSectionView.Clearance, Integer>(RoadSectionView.Clearance.class);
        for (var p : protectedWrites) {
            var cell = road.get(p);
            if (AIR.contains(cell.target()))
                clears.merge(Objects.requireNonNullElse(cell.clearance(), RoadSectionView.Clearance.UNKNOWN), 1, Integer::sum);
        }
        var first = java.util.stream.Stream.of(duplicates, protectedWrites, unresolved, held.keySet())
            .flatMap(Set::stream).min(Comparator.comparingInt(Position::x).thenComparingInt(Position::y)
                .thenComparingInt(Position::z)).orElse(null);
        return new BridgeRoadCandidates(road, bridge, held, clipped, excluded, shared, duplicates, protectedWrites, unresolved, clears, first);
    }

    private static boolean identicalSurface(RoadSectionView source, Cell cell, String state) {
        return cell != null && !AIR.contains(state) && source.road().equals(cell.surfaceRoad())
            && state.equals(cell.expectedMaterial()) && state.equals(cell.target())
            && cell.role() != null && cell.role().equals(cell.expectedLayer())
            && SURFACE_LAYERS.contains(cell.role());
    }
}
