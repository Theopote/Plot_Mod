package com.plot.plugin.bridge;

import com.plot.api.world.RoadSectionView;
import com.plot.plugin.bridge.BridgeProject.*;
import java.util.List;
import java.util.UUID;

/** Read-only import. Resync replaces only the source geometry and elevation. */
final class BridgeRoadImport {
    private BridgeRoadImport() {}

    static Design create(String name, RoadSectionView source) {
        int width = source.totalWidth();
        var b = source.bands();
        var palette = b.palette() != null ? b.palette() : new RoadSectionView.Palette(
            "minecraft:smooth_stone", "minecraft:andesite", "minecraft:green_concrete",
            "minecraft:stone_bricks", "minecraft:stone_bricks");
        var outer = new java.util.ArrayList<BridgeCrossSection.Band>();
        add(outer, BridgeCrossSection.Kind.WALK, b.sidewalk(), palette.sidewalk());
        add(outer, BridgeCrossSection.Kind.TRAVEL, b.bike(), palette.bike());
        add(outer, BridgeCrossSection.Kind.EDGE, b.shoulder(), palette.shoulder());
        var bands = new java.util.ArrayList<>(outer);
        add(bands, BridgeCrossSection.Kind.TRAVEL, b.medianStart(), palette.travel());
        add(bands, BridgeCrossSection.Kind.MEDIAN, b.medianWidth(), palette.median());
        add(bands, BridgeCrossSection.Kind.TRAVEL,
            source.carriagewayWidth() - b.medianStart() - b.medianWidth(), palette.travel());
        bands.addAll(outer.reversed());
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD, bands);
        var slab = BridgeProject.PRESETS.get(BridgeProject.SLAB);
        var section = new Section(slab.structure(), 1, width, slab.thickness(), slab.materials(),
            null, null, null, null, null, cross);
        return checked(new Design(UUID.randomUUID(), 1, name, path(source), walk(source), section,
            profile(source), null, source));
    }

    private static void add(List<BridgeCrossSection.Band> bands, BridgeCrossSection.Kind kind, int width, String state) {
        if (width > 0) bands.add(new BridgeCrossSection.Band(kind, width, state));
    }

    enum SyncStatus { UNAVAILABLE, OUT_OF_RANGE, CHANGED, CURRENT }

    static SyncStatus syncStatus(RoadSectionView old, RoadSectionView current) {
        if (old == null || !old.sameSource(current)) return SyncStatus.UNAVAILABLE;
        if (old.from() < current.from() || old.to() > current.to()) return SyncStatus.OUT_OF_RANGE;
        return old.equals(current.slice(old.from(), old.to())) ? SyncStatus.CURRENT : SyncStatus.CHANGED;
    }

    static Design resync(Design previous, RoadSectionView current) {
        var old = previous.source();
        if (old == null || !old.sameSource(current)) throw new IllegalArgumentException("road_source");
        var range = current.slice(old.from(), old.to());
        return checked(new Design(previous.id(), Math.incrementExact(previous.revision()), previous.name(),
            path(range), walk(range), previous.section(), profile(range), previous.spans(), range));
    }

    /** Creates an independent, constructible bridge copy detached from road ownership. */
    static Design detachCopy(Design imported, String newName) {
        if (imported == null) throw new IllegalArgumentException("road_source");
        return new Design(UUID.randomUUID(), 1, newName, imported.alignment(), imported.elevation(),
            imported.section(), imported.profile(), imported.spans(), null);
    }

    record Comparison(int overlappingWrites, int differingTargets, int unmatchedSurfaces,
                      int differentSurfaceMaterials, int changedRoadTargets, int changedRoadLayers,
                      RoadSectionView.Position firstOverlap, String firstRoles, RoadSectionView.Position firstGap,
                      java.util.Optional<Partition> partition, java.util.Optional<BridgeRoadCandidates> candidates) {
        java.util.Optional<Coverage> coverage() { return partition.map(Partition::coverage); }
    }

    record Coverage(int expected, int roadOnly, RoadSectionView.Position firstRoadOnly) {}

    /** Evidence only. No category authorizes removal of a road write. */
    enum Boundary { SHARED, ROAD_ONLY, END_SHARED, END_EXTRA, HEIGHT_MISMATCH, DECK_EXTRA }
    static final class Partition {
        private final Coverage coverage;
        private final java.util.Map<RoadSectionView.Position, Boundary> cells;
        private final java.util.Set<RoadSectionView.Position> otherOverlaps;
        private final int[] counts = new int[Boundary.values().length];

        private Partition(Coverage coverage, java.util.Map<RoadSectionView.Position, Boundary> cells,
                          java.util.Set<RoadSectionView.Position> otherOverlaps) {
            this.coverage = coverage;
            this.cells = java.util.Map.copyOf(cells);
            this.otherOverlaps = java.util.Set.copyOf(otherOverlaps);
            for (var kind : cells.values()) counts[kind.ordinal()]++;
        }
        Coverage coverage() { return coverage; }
        java.util.Map<RoadSectionView.Position, Boundary> cells() { return cells; }
        java.util.Set<RoadSectionView.Position> otherOverlaps() { return otherOverlaps; }
        int count(Boundary kind) { return counts[kind.ordinal()]; }
        @Override public boolean equals(Object obj) {
            return obj instanceof Partition other && coverage.equals(other.coverage)
                && cells.equals(other.cells) && otherOverlaps.equals(other.otherOverlaps);
        }
        @Override public int hashCode() { return java.util.Objects.hash(coverage, cells, otherOverlaps); }
    }

    // Project cell centers onto the original road, even after bridge edits. At a bend
    // equally near legs can disagree on slice membership; do not claim coverage then.
    static Boolean inSlice(RoadSectionView s, RoadSectionView.Position p) {
        double x = s.x0(), z = s.z0(), start = 0, best = Double.POSITIVE_INFINITY;
        Boolean inside = null;
        for (int i = 0; i <= s.via().size(); i++) {
            var v = i == s.via().size() ? null : s.via().get(i);
            double endX = v == null ? s.x1() : v.x(), endZ = v == null ? s.z1() : v.z();
            double end = v == null ? s.length() : v.station();
            double dx = endX - x, dz = endZ - z;
            double px = p.x() + .5 - x, pz = p.z() + .5 - z;
            double t = (px * dx + pz * dz) / (dx * dx + dz * dz);
            double clamped = Math.clamp(t, 0, 1);
            double ex = px - clamped * dx, ez = pz - clamped * dz;
            double distance = ex * ex + ez * ez;
            double station = start + clamped * (end - start);
            boolean member = !(i == 0 && t < 0) && station >= s.from() && station < s.to();
            if (distance < best - 1e-9) {
                best = distance;
                inside = member;
            } else if (Math.abs(distance - best) <= 1e-9 && inside != null && inside != member) {
                inside = null;
            }
            x = endX;
            z = endZ;
            start = end;
        }
        return inside;
    }

    private static java.util.Optional<Partition> partition(RoadSectionView source, BridgePlacementPlan plan,
            java.util.Map<RoadSectionView.Position, BridgePlacementPlan.Write> writes,
            java.util.Map<RoadSectionView.Position, RoadSectionView.Cell> targets) {
        var surfaces = source.selectedSurfaces();
        if (surfaces.isEmpty()) return java.util.Optional.empty();
        var order = java.util.Comparator.comparingInt(RoadSectionView.Position::x)
            .thenComparingInt(RoadSectionView.Position::y).thenComparingInt(RoadSectionView.Position::z);
        int expected = 0, missing = 0;
        var cells = new java.util.HashMap<RoadSectionView.Position, Boundary>();
        var columns = new java.util.HashSet<RoadSectionView.Column>();
        var other = new java.util.HashSet<RoadSectionView.Position>();
        RoadSectionView.Position first = null;
        for (var p : surfaces.get()) {
            Boolean member = inSlice(source, p);
            if (member == null) return java.util.Optional.empty();
            var w = writes.get(p);
            boolean deck = w != null && plan.roles().get(w) == Role.DECK_SURFACE;
            if (!member) {
                if (deck) cells.put(p, Boundary.END_SHARED);
                continue;
            }
            expected++;
            columns.add(p.column());
            if (deck) {
                cells.put(p, Boundary.SHARED);
                continue;
            }
            cells.put(p, Boundary.ROAD_ONLY);
            missing++;
            if (first == null || order.compare(p, first) < 0) first = p;
        }
        for (var entry : writes.entrySet()) {
            var p = entry.getKey();
            var target = targets.get(p);
            boolean sameEdge = target != null && source.road().equals(target.surfaceRoad());
            if (surfaces.get().contains(p) != sameEdge) throw new IllegalArgumentException("road_source");
            boolean deck = plan.roles().get(entry.getValue()) == Role.DECK_SURFACE;
            if (target != null && target.target() != null && (!deck || !sameEdge)) other.add(p);
            if (!deck || cells.containsKey(p)) continue;
            Boolean member = inSlice(source, p);
            if (member == null) return java.util.Optional.empty();
            cells.put(p, !member ? Boundary.END_EXTRA
                : columns.contains(p.column()) ? Boundary.HEIGHT_MISMATCH : Boundary.DECK_EXTRA);
        }
        return java.util.Optional.of(new Partition(new Coverage(expected, missing, first), cells, other));
    }

    /** Diagnostic only. No matches, even a perfect surface match, can grant ownership. */
    static Comparison compare(Design design, BridgePlacementPlan plan) {
        if (design.source() == null || !plan.importOnly() || !plan.key().bridge().equals(design.id())
                || plan.key().revision() != design.revision() || !plan.isUsableForPreview(plan.key(), plan.job()))
            throw new IllegalArgumentException("road_source");
        var positions = new java.util.LinkedHashMap<RoadSectionView.Position, BridgePlacementPlan.Write>();
        for (var w : plan.writes()) positions.put(new RoadSectionView.Position(w.x(), w.y(), w.z()), w);
        var cells = design.source().inspect(positions.keySet());
        int overlaps = 0, differs = 0, gaps = 0;
        int materials = 0, targets = 0, layers = 0;
        RoadSectionView.Position first = null;
        RoadSectionView.Position firstGap = null;
        String firstRoles = "";
        for (var entry : positions.entrySet()) {
            var cell = cells.get(entry.getKey());
            var role = plan.roles().get(entry.getValue());
            if (role == Role.DECK_SURFACE) {
                if (cell == null || !design.source().road().equals(cell.surfaceRoad())) {
                    gaps++;
                    if (firstGap == null) firstGap = entry.getKey();
                } else {
                    if (cell.expectedMaterial() != null) {
                        if (!cell.expectedMaterial().equals(entry.getValue().state())) materials++;
                        if (!cell.expectedMaterial().equals(cell.target())) targets++;
                    }
                    if (cell.expectedLayer() != null && !cell.expectedLayer().equals(cell.role())) layers++;
                }
            }
            if (cell == null || cell.target() == null) continue;
            if (first == null) {
                first = entry.getKey();
                firstRoles = role + " / " + cell.role();
            }
            overlaps++;
            if (!cell.target().equals(entry.getValue().state())) differs++;
        }
        var split = partition(design.source(), plan, positions, cells);
        var candidates = split.flatMap(parts -> design.source().planCells().map(full ->
            BridgeRoadCandidates.derive(design.source(), plan, parts, full, cells)));
        return new Comparison(overlaps, differs, gaps, materials, targets, layers, first, firstRoles, firstGap,
            split, candidates);
    }
    private static int walk(RoadSectionView source) { return Math.addExact(source.surfaceAt(source.from()), 1); }

    private static BridgeProfile profile(RoadSectionView s) {
        int end = Math.addExact(s.surfaceAt(s.to()), 1);
        return end == walk(s) ? null : new BridgeProfile(end, List.of());
    }

    private static Design checked(Design design) {
        var s = design.source();
        if (s.heights().isEmpty() || matches(design)) return design;
        var controls = new java.util.ArrayList<BridgeProfile.Control>();
        int y = walk(s);
        // Bracket isolated unit changes symmetrically around the raster boundary.
        // Leave a margin for millionth-station rounding and reject crowded transitions.
        double last = s.from();
        for (int i = (int) Math.floor(s.from()) + 1; i < s.to(); i++) {
            int next = Math.addExact(s.surfaceAt(i), 1);
            if (next == y) continue;
            if (Math.abs((long) next - y) != 1 || i - .75 - last < 1.01 || s.to() - i < 1.76
                    || controls.size() + 2 > BridgeProfile.MAX_CONTROLS)
                throw new IllegalArgumentException("road_grade");
            controls.add(control(s, i - .75, y));
            controls.add(control(s, i + .75, next));
            last = i + .75;
            y = next;
        }
        if (controls.isEmpty() || y != Math.addExact(s.surfaceAt(s.to()), 1))
            throw new IllegalArgumentException("road_grade");
        var fitted = new Design(design.id(), design.revision(), design.name(), design.alignment(),
            design.elevation(), design.section(), new BridgeProfile(y, controls), design.spans(), s);
        if (!matches(fitted)) throw new IllegalArgumentException("road_grade");
        return fitted;
    }

    private static BridgeProfile.Control control(RoadSectionView s, double station, int y) {
        int fraction = (int) Math.round((station - s.from()) * BridgeProfile.SCALE / (s.to() - s.from()));
        return new BridgeProfile.Control(fraction, y);
    }

    // Both linear and piecewise grades must match the actual planner's deck columns.
    private static boolean matches(Design design) {
        var s = design.source();
        var alignment = BridgePath.resolve(design.alignment(), s.totalWidth());
        for (var sweep : BridgePlanner.prepare(design).sweeps()) {
            if (sweep.role() != Role.DECK_SURFACE) continue;
            for (var row : sweep.rows()) for (int x = row.start(); x < row.end(); x++) {
                double station = s.from() + alignment.nearestStation(x, row.z());
                if (s.surfaceAt(Math.clamp(station, s.from(), s.to())) != sweep.top() - 1)
                    return false;
            }
        }
        return true;
    }

    static Alignment path(RoadSectionView s) {
        var via = s.via().stream().filter(p -> p.station() > s.from() && p.station() < s.to())
            .map(p -> new BridgePath.Point(p.x(), p.z())).toList();
        Double center = s.bands().rasterCenter();
        boolean snapX = center != null && s.x0() == s.x1();
        boolean snapZ = center != null && s.z0() == s.z1();
        var a = new Alignment(Space.WORLD_XZ, snapX ? center : s.x(s.from()), snapZ ? center : s.z(s.from()),
            snapX ? center : s.x(s.to()), snapZ ? center : s.z(s.to()),
            via.isEmpty() ? null : new BridgePath.Shape(via, 0));
        if (!via.isEmpty()) BridgePath.construction(a, s.totalWidth());
        return a;
    }
}
