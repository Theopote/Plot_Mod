package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.plot.plugin.bridge.SlabPlanner.MAX_WRITES;

/** Bounded horizontal layout, followed by explicit, client-thread terrain capture. */
final class BridgeSupports {
    static final int MAX_COLUMNS = ProbeBudget.MAX_COLUMNS, MAX_DEPTH = 96, READ_LIMIT = ProbeBudget.READ_LIMIT;

    enum Kind { AIR, WATER_SOURCE, FLOWING_WATER, SUPPORT_GROUND, PROTECTED, UNAVAILABLE }

    record Cell(int x, int z) {}
    record Ground(int y, String state) {}
    record ExcavationAdmission(boolean clearable, String neighborHazard) {}
    record Sample(Kind kind, String state, ExcavationAdmission admission) {
        Sample(Kind kind, String state) { this(kind, state, null); }
        static Sample air() { return new Sample(Kind.AIR, null); }
        static Sample of(Kind kind, String state) { return new Sample(kind, state); }
    }
    record Station(Set<Cell> cap, Set<Cell> feet) {}
    record CapLevel(int bottom, int top) {
        CapLevel {
            if (bottom >= top) throw new IllegalArgumentException("contact");
        }
    }

    record Layout(int top, int bottom, List<Station> stations, Map<Cell, CapLevel> levels) {
        Layout {
            stations = List.copyOf(stations);
            levels = Map.copyOf(levels);
            if (!levels.isEmpty()) {
                int count = 0;
                for (var station : stations) {
                    if (!levels.keySet().containsAll(station.cap)) throw new IllegalArgumentException("contact");
                    count += station.cap.size();
                }
                if (levels.size() != count) throw new IllegalArgumentException("contact");
            }
        }

        Layout(int top, int bottom, List<Station> stations) {
            this(top, bottom, stations, Map.of());
        }

        // Graded superstructure outside cap columns always belongs to the upper wave.
        int top(Cell c) {
            if (levels.isEmpty()) return top;
            CapLevel level = levels.get(c);
            return level == null ? Integer.MIN_VALUE : level.top;
        }
        int bottom(Cell c) {
            if (levels.isEmpty()) return bottom;
            CapLevel level = levels.get(c);
            return level == null ? Integer.MIN_VALUE : level.bottom;
        }
        int top(Write w) { return top(new Cell(w.x(), w.z())); }
        int bottom(Write w) { return bottom(new Cell(w.x(), w.z())); }
    }
    static final class Problem extends IllegalArgumentException {
        final Cell cell;
        final Integer y;
        final String detail;
        Problem(String code, Cell cell) { this(code, cell, null, null); }
        Problem(String code, Cell cell, Integer y, String detail) {
            super(code);
            this.cell = cell;
            this.y = y;
            this.detail = detail;
        }
    }

    /** Classifies one column cell. Never uses null to mean air, fluid, and unknown together. */
    interface Land extends SlabPlanner.Site {
        Sample probe(Cell c, int y);
        default Sample probeExcavation(Cell c, int y) { return probe(c, y); }
        /** Bounds/chunk/reachability only — overlay type is separate. */
        default void checkReachable(int x, int z, int y) { checkColumn(x, z, y, y + 1); }
        /**
         * Loaded-chunk column top hint for approach surface search (not pier support search).
         * Default falls back to {@code fallback} when the site has no heightmap.
         */
        default int columnTopY(Cell c, int fallback) { return fallback; }
    }

    /** Observed world contents for continuity; null/air-like means empty. */
    @FunctionalInterface
    interface Looking {
        String block(Cell c, int y);
    }

    static boolean active(Design d) {
        return d.section().support() != null && BridgeSpans.count(d) > 1;
    }

    static boolean allowWater(Design d) {
        return active(d) && d.section().support().allowWater();
    }

    static Set<Cell> rectangle(Design d, BridgePath path, int n, int i, double offset, int width, int depth) {
        int numerator = BridgeSpans.custom(d) ? d.spans().marks().get(i).fraction() : i;
        int denominator = BridgeSpans.custom(d) ? BridgeSpans.SCALE : n;
        return stationRect(d, path, numerator, denominator, offset, width, depth);
    }

    static Set<Cell> stationRect(Design d, BridgePath path, int numerator, int denominator,
                                 double offset, int width, int depth) {
        var cells = new LinkedHashSet<Cell>();
        if (path != null) {
            var frame = path.at(path.length() * ((double) numerator / denominator));
            var left = frame.point().shift(-frame.tz() * (offset + width / 2.0), frame.tx() * (offset + width / 2.0));
            var right = left.shift(frame.tz() * width, -frame.tx() * width);
            double dx = frame.tx() * depth / 2, dz = frame.tz() * depth / 2;
            BridgeCurvedLayout.cover(cells, left.shift(-dx, -dz), left.shift(dx, dz),
                right.shift(dx, dz), right.shift(-dx, -dz));
        } else {
            if (BridgeSpans.custom(d) && BridgeSpans.swapped(d)) numerator = denominator - numerator;
            SlabPlanner.support(d, numerator, denominator, offset, width, depth,
            (z, start, end) -> {
                for (int x = start; x < end; x++) cells.add(new Cell(x,z));
            });
        }
        if (cells.isEmpty()) throw new IllegalArgumentException("contact");
        return cells;
    }

    private static void separate(Set<Cell> existing, Set<Cell> next) {
        for (Cell c : next) if (existing.contains(c) || existing.contains(new Cell(c.x-1,c.z))
                || existing.contains(new Cell(c.x+1,c.z)) || existing.contains(new Cell(c.x,c.z-1))
                || existing.contains(new Cell(c.x,c.z+1))) throw new Problem("pier_overlap", c);
    }

    static Layout prepare(Design d, int upper, List<Set<Cell>> bearings) {
        Section s = d.section();
        var spec = s.support();
        int n = BridgeSpans.count(d);
        var path = d.alignment().shape() == null ? null : BridgePath.construction(d.alignment(), s.width());
        int top = BridgePlanner.BeamLevels.of(d).bearingY();
        if (spec.capWidth() > s.width() || (path == null ? d.alignment().length() : path.length()) / n <= spec.capDepth())
            throw new IllegalArgumentException("pier_overlap");
        if (BridgeSpans.custom(d)) {
            double length = path == null ? d.alignment().length() : path.length();
            for (int i = 1; i <= n; i++) {
                int delta = d.spans().marks().get(i).fraction() - d.spans().marks().get(i - 1).fraction();
                if (length * delta <= (double) spec.capDepth() * BridgeSpans.SCALE)
                    throw new IllegalArgumentException("pier_overlap");
            }
        }
        int columns = spec.type() == Pier.DOUBLE ? 2 : 1;
        if ((long)(n-1)*columns*spec.width()*spec.depth() > MAX_COLUMNS)
            throw new IllegalArgumentException("terrain_budget");
        var allCaps = new HashSet<Cell>();
        var stations = new ArrayList<Station>();
        int samples = 0;
        for (int i=1; i<n; i++) {
            var cap = rectangle(d, path, n, i, 0,spec.capWidth(),spec.capDepth());
            if (d.spans() != null && d.spans().blocked(cap)) {
                boolean locked = BridgeSpans.custom(d) && d.spans().marks().get(i).locked();
                throw new Problem(locked ? "span_locked" : "span_zone", cap.iterator().next());
            }
            separate(allCaps,cap);
            allCaps.addAll(cap);
            for (var bearing : bearings)
                if (Collections.disjoint(cap,bearing)) throw new Problem("contact",cap.iterator().next());
            var feet = new LinkedHashSet<Cell>();
            for (int j=0;j<columns;j++) {
                double u = (j-.5)*spec.spacing();
                var foot = rectangle(d, path, n, i, u,spec.width(),spec.depth());
                separate(feet,foot);
                for (Cell c : foot) for (int dx : new int[]{-1,1}) for (int dz : new int[]{-1,1})
                    if (feet.contains(new Cell(c.x+dx,c.z+dz))) throw new Problem("pier_overlap",c);
                if (!cap.containsAll(foot)) throw new Problem("contact",foot.iterator().next());
                feet.addAll(foot);
            }
            samples += feet.size();
            if (samples > MAX_COLUMNS) throw new IllegalArgumentException("terrain_budget");
            if (upper + allCaps.size()*spec.capHeight() + samples > MAX_WRITES)
                throw new IllegalArgumentException("budget");
            stations.add(new Station(Collections.unmodifiableSet(cap),Collections.unmodifiableSet(feet)));
        }
        return new Layout(top,top-spec.capHeight(),List.copyOf(stations));
    }

    record Snapshot(Layout layout, Map<Cell,Ground> ground, Map<String,String> water, String pierMaterial,
                    String capMaterial, boolean allowWater, String digest, int caps, int piers,
                    int wetColumns, int waterBlocks, BridgeAbutments.Terrain abutments,
                    BridgeApproachPlanner.Terrain approach) {
        Snapshot {
            ground = Map.copyOf(ground);
            water = Map.copyOf(water);
        }

        void validateCutDependencies(Key key, List<Write> writes) {
            if (approach.digest().isBlank() || !key.terrain().endsWith("/" + digest)
                || !(digest.equals(approach.digest()) || digest.endsWith("/" + approach.digest())))
                throw new IllegalArgumentException("expired");
            var targets = new HashMap<String, String>();
            for (Write w : writes) {
                String k = BridgeApproachPlanner.Terrain.key(w.x(), w.y(), w.z());
                targets.put(k, w.state());
            }
            for (var col : approach.cutColumns()) {
                Cell c = col.cell();
                Ground pier = ground.get(c);
                Ground abut = abutments == null ? null : abutments.ground().get(c);
                if (atRisk(pier, col) || atRisk(abut, col))
                    throw new Problem("abut_conflict", c);
                String surface = BridgeApproachPlanner.Terrain.key(c.x(), col.surfaceY(), c.z());
                String foundation = BridgeApproachPlanner.Terrain.key(c.x(), col.foundationY(), c.z());
                boolean pave = approach.surfaceKeys().contains(surface);
                if (targets.containsKey(foundation) || pave == approach.reusedKeys().contains(surface)
                    || !Objects.equals(targets.get(surface), pave ? approach.surfaceMaterial() : null)
                    || !Objects.equals(approach.paveBaselines().get(surface), pave ? col.surfaceBaseline() : null))
                    throw new Problem("excavation_support", c);
                for (int offset = 0; offset < BridgeApproachAnalysis.CLEARANCE; offset++) {
                    String k = BridgeApproachPlanner.Terrain.key(c.x(), col.walkY() + offset, c.z());
                    if (targets.containsKey(k) && !approach.cutKeys().contains(k))
                        throw new Problem("clearance", c);
                }
            }
        }

        private static boolean atRisk(Ground support, BridgeApproachExcavation.ColumnEvidence col) {
            return support != null && support.y() >= col.surfaceY() && support.y() <= col.groundY();
        }

        Snapshot(Layout layout, Map<Cell,Ground> ground, Map<String,String> water, String pierMaterial,
                 String capMaterial, boolean allowWater, String digest, int caps, int piers,
                 int wetColumns, int waterBlocks) {
            this(layout, ground, water, pierMaterial, capMaterial, allowWater, digest, caps, piers,
                wetColumns, waterBlocks, BridgeAbutments.Terrain.none(), BridgeApproachPlanner.Terrain.none());
        }

        Snapshot(Layout layout, Map<Cell,Ground> ground, Map<String,String> water, String pierMaterial,
                 String capMaterial, boolean allowWater, String digest, int caps, int piers,
                 int wetColumns, int waterBlocks, BridgeAbutments.Terrain abutments) {
            this(layout, ground, water, pierMaterial, capMaterial, allowWater, digest, caps, piers,
                wetColumns, waterBlocks, abutments, BridgeApproachPlanner.Terrain.none());
        }

        Snapshot(Layout layout, Map<Cell,Ground> ground, String digest, int caps, int piers) {
            this(layout, ground, Map.of(), "", "", false, digest, caps, piers, 0, 0);
        }

        Snapshot withAbutments(BridgeAbutments.Terrain next) {
            String combined = digest + (next == null || next.isEmpty() ? "" : "/" + next.digest());
            return new Snapshot(layout, ground, water, pierMaterial, capMaterial, allowWater, combined,
                caps, piers, wetColumns, waterBlocks,
                next == null ? BridgeAbutments.Terrain.none() : next, approach);
        }

        Snapshot withApproach(BridgeApproachPlanner.Terrain next) {
            String combined = digest + (next == null || next.isEmpty() ? "" : "/" + next.digest());
            return new Snapshot(layout, ground, water, pierMaterial, capMaterial, allowWater, combined,
                caps, piers, wetColumns, waterBlocks, abutments,
                next == null ? BridgeApproachPlanner.Terrain.none() : next);
        }

        Key bind(Key base) {
            return new Key(base.project(),base.bridge(),base.revision(),base.world(),base.dimension(),
                base.session(),base.projection(),base.terrain()+"/"+digest,base.materials(),base.algorithm(),base.policy());
        }

        String waterAt(int x, int y, int z) {
            return water.get(x + "," + y + "," + z);
        }

        int rank(Write w) {
            // Cuts first (with fill) so AIR clears apply before pave/surface.
            if (approach != null && !approach.isEmpty() && approach.isCut(w)) return 0;
            if (approach != null && !approach.isEmpty() && approach.isFill(w)) return 0;
            if (approach != null && !approach.isEmpty() && approach.isSurface(w)) return 2;
            if (abutments != null && !abutments.isEmpty()
                    && abutments.containsBody(new Cell(w.x(), w.z()), w.y())) {
                return 0;
            }
            if (w.y() < layout.bottom(w)) return 0;
            if (w.y() < layout.top(w)) return 1;
            return 2;
        }

        /** Pier layer height above ground for dependency waves; -1 if not a pier shaft cell. */
        int pierLayer(Write w) {
            if (approach != null && !approach.isEmpty()
                && (approach.isFill(w) || approach.isSurface(w) || approach.isCut(w))) return -1;
            if (w.y() >= layout.bottom(w)) return -1;
            if (abutments != null && !abutments.isEmpty()
                    && abutments.containsBody(new Cell(w.x(), w.z()), w.y())) return -1;
            // Abutment column XZ still holds upper structure above bearing top — those are not piers.
            if (abutments != null && abutments.ground().containsKey(new Cell(w.x(), w.z()))) return -1;
            Ground g = ground.get(new Cell(w.x(), w.z()));
            return g == null ? -1 : w.y() - g.y();
        }

        /** Abutment stack layer above ground; -1 if not an abutment body cell. */
        int abutmentLayer(Write w) {
            if (abutments == null || abutments.isEmpty()) return -1;
            if (approach != null && !approach.isEmpty()
                && (approach.isFill(w) || approach.isSurface(w) || approach.isCut(w))) return -1;
            return abutments.abutmentLayer(w);
        }

        /** Approach fill layer above ground; -1 if not approach fill. */
        int approachFillLayer(Write w) {
            if (approach == null || approach.isEmpty()) return -1;
            return approach.fillLayer(w);
        }

        private boolean clearance(Land site, Cell c, int y) {
            Sample s = site.probe(c, y);
            String planned = waterAt(c.x, y, c.z);
            if (planned != null) {
                return allowWater && (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER);
            }
            return s.kind() == Kind.AIR;
        }

        private boolean groundMatches(Land site, Cell c) {
            Ground g = ground.get(c);
            if (g == null) return false;
            Sample s = site.probe(c, g.y);
            return s.kind() == Kind.SUPPORT_GROUND && g.state.equals(s.state());
        }

        private boolean pierContinuous(Looking world, Cell foot, int from, int toExclusive) {
            for (int y = from; y < toExclusive; y++) {
                if (!pierMaterial.equals(world.block(foot, y))) return false;
            }
            return true;
        }

        private boolean feetGroundOk(Land site, Station station) {
            for (Cell foot : station.feet) if (!groundMatches(site, foot)) return false;
            return true;
        }

        private boolean abutmentColumn(Cell c) {
            return abutments != null && !abutments.isEmpty() && abutments.ground().containsKey(c);
        }

        private boolean abutmentGroundMatches(Land site, Cell c) {
            Ground g = abutments.ground().get(c);
            if (g == null) return false;
            Sample s = site.probe(c, g.y());
            return s.kind() == Kind.SUPPORT_GROUND && g.state().equals(s.state());
        }

        private boolean abutmentContinuous(Looking world, Cell foot, int from, int toExclusive) {
            String mat = abutments.material();
            for (int y = from; y < toExclusive; y++) {
                if (!mat.equals(world.block(foot, y))) return false;
            }
            return true;
        }

        boolean abutmentsIntact(Looking world) {
            if (abutments == null || abutments.isEmpty()) return true;
            for (var e : abutments.ground().entrySet()) {
                Cell foot = e.getKey();
                if (!abutmentContinuous(world, foot, e.getValue().y() + 1, abutments.columnTop(foot)))
                    return false;
            }
            return true;
        }

        boolean groundIntact(Land site) {
            for (Station station : layout.stations) if (!feetGroundOk(site, station)) return false;
            if (!BridgeAbutments.groundIntact(abutments, site)) return false;
            return BridgeApproachPlanner.approachGroundIntact(approach, site);
        }

        boolean shaftsIntact(Looking world) {
            for (Station station : layout.stations) {
                for (Cell foot : station.feet) {
                    Ground base = ground.get(foot);
                    if (base == null || !pierContinuous(world, foot, base.y + 1, layout.bottom(foot))) return false;
                }
            }
            return true;
        }

        boolean capsIntact(Looking world) {
            if (capMaterial == null || capMaterial.isEmpty()) return true;
            for (Station station : layout.stations) for (Cell c : station.cap)
                for (int y = layout.bottom(c); y < layout.top(c); y++)
                    if (!capMaterial.equals(world.block(c, y))) return false;
            return true;
        }

        /** Use the strongest prerequisite in the wave, including on partial replay. */
        boolean stageReady(List<BlockWrite> upcoming, Land site, Looking world) {
            boolean needsShafts = false;
            for (var write : upcoming) {
                var pos = write.pos();
                int y = pos.getY();
                var cell = new Cell(pos.getX(), pos.getZ());
                if (approach != null && approach.isApproach(cell.x(), y, cell.z())) continue;
                if (abutments != null && abutments.containsBody(cell, y)) continue;
                if (y >= layout.top(cell)) return structureIntact(site, world);
                if (y >= layout.bottom(cell)) needsShafts = true;
            }
            return !needsShafts || supportsIntact(site, world);
        }

        /** Ground + shafts (legacy facade). Caps are checked via {@link #structureIntact}. */
        boolean supportsIntact(Land site, Looking world) {
            return groundIntact(site) && shaftsIntact(world) && abutmentsIntact(world);
        }

        /** Full support chain including caps — upper stage and final settle. */
        boolean structureIntact(Land site, Looking world) {
            return groundIntact(site) && shaftsIntact(world) && abutmentsIntact(world)
                && capsIntact(world)
                && BridgeApproachPlanner.approachStructureIntact(approach, world);
        }

        private boolean isPierFootingAdjacent(Cell c, int y) {
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                Ground ng = ground.get(new Cell(c.x() + d[0], c.z() + d[1]));
                if (ng != null && y == ng.y() + 1) return true;
            }
            return false;
        }

        /**
         * Integrity scoped to historical / remaining targets — not the full original plan.
         * Pier scope → ground + continuity below those cells; caps → shafts; upper → caps too.
         */
        boolean supportsFor(Land site, Looking world, Collection<Write> scope) {
            if (scope == null || scope.isEmpty()) return true;
            if (!BridgeApproachPlanner.approachSupportsFor(approach, site, world, scope)) return false;
            boolean anyPier = false, anyCap = false, anyUpper = false, anyAbut = false;
            var feetNeeded = new HashSet<Cell>();
            var abutNeeded = new HashSet<Cell>();
            var stationsNeeded = new HashSet<Station>();
            for (Write w : scope) {
                Cell c = new Cell(w.x(), w.z());
                if (approach != null && !approach.isEmpty()
                    && (approach.isFill(w) || approach.isSurface(w) || approach.isCut(w))) {
                    continue; // validated above
                }
                if (abutments != null && abutments.containsBody(c, w.y())) {
                    anyAbut = true;
                    abutNeeded.add(c);
                    Ground g = abutments.ground().get(c);
                    if (g == null || !abutmentGroundMatches(site, c)) return false;
                    if (!abutmentContinuous(world, c, g.y() + 1, w.y() + 1)) return false;
                    continue;
                }
                if (w.y() >= layout.top(w)) {
                    anyUpper = true;
                    for (Station s : layout.stations) stationsNeeded.add(s);
                } else if (w.y() >= layout.bottom(w)) {
                    anyCap = true;
                    Station s = stationForCap(c);
                    if (s != null) stationsNeeded.add(s);
                } else {
                    Ground g = ground.get(c);
                    if (g == null) {
                        Station s = stationForCap(c);
                        if (s != null) {
                            anyUpper = true;
                            stationsNeeded.add(s);
                            continue;
                        }
                        if (isPierFootingAdjacent(c, w.y())) {
                            anyUpper = true;
                            continue;
                        }
                        return false;
                    }
                    anyPier = true;
                    feetNeeded.add(c);
                    if (!groundMatches(site, c)) return false;
                    if (!pierContinuous(world, c, g.y + 1, w.y() + 1)) return false;
                }
            }
            if (anyCap || anyUpper) {
                for (Station s : stationsNeeded.isEmpty() ? layout.stations : stationsNeeded) {
                    if (!feetGroundOk(site, s)) return false;
                    for (Cell foot : s.feet) {
                        Ground base = ground.get(foot);
                        if (base == null || !pierContinuous(world, foot, base.y + 1, layout.bottom(foot))) return false;
                    }
                }
            }
            if (anyUpper && !abutmentsIntact(world)) return false;
            // Cap-in-history: verify scoped cap cells themselves, not only shafts below.
            if (anyCap && capMaterial != null && !capMaterial.isEmpty()) {
                for (Write w : scope) {
                    Cell c = new Cell(w.x(), w.z());
                    if (abutments != null && abutments.containsBody(c, w.y())) continue;
                    if (w.y() < layout.bottom(w) || w.y() >= layout.top(w)) continue;
                    if (!capMaterial.equals(world.block(c, w.y()))) return false;
                }
            }
            if (anyUpper) {
                for (Station s : stationsNeeded.isEmpty() ? layout.stations : stationsNeeded) {
                    if (capMaterial == null || capMaterial.isEmpty()) continue;
                    for (Cell c : s.cap)
                        for (int y = layout.bottom(c); y < layout.top(c); y++)
                            if (!capMaterial.equals(world.block(c, y))) return false;
                }
            }
            if (anyAbut && !abutNeeded.stream().allMatch(this::abutmentColumn)) return false;
            return !anyPier || feetNeeded.stream().allMatch(f -> ground.containsKey(f));
        }

        boolean waterStillMatches(Land site) {
            for (var entry : water.entrySet()) {
                String[] parts = entry.getKey().split(",");
                Cell c = new Cell(Integer.parseInt(parts[0]), Integer.parseInt(parts[2]));
                int y = Integer.parseInt(parts[1]);
                Sample s = site.probe(c, y);
                if (s.kind() != Kind.WATER_SOURCE || !entry.getValue().equals(s.state())) return false;
            }
            return true;
        }

        void verify(Land site) {
            for (var entry : ground.entrySet()) {
                Cell c = entry.getKey();
                Ground g = entry.getValue();
                Sample soil = site.probe(c, g.y);
                if (soil.kind() != Kind.SUPPORT_GROUND || !g.state.equals(soil.state))
                    throw new Problem("terrain_changed", c);
                for (int y = g.y + 1; y < layout.bottom(c); y++) {
                    Sample open = site.probe(c, y);
                    if (open.kind() == Kind.AIR) continue;
                    if (allowWater && (open.kind() == Kind.WATER_SOURCE || open.kind() == Kind.FLOWING_WATER)) {
                        String expected = waterAt(c.x, y, c.z);
                        if (expected != null) continue;
                    }
                    throw new Problem(open.kind() == Kind.WATER_SOURCE || open.kind() == Kind.FLOWING_WATER
                        ? "pier_water" : "pier_blocked", c, y, open.state());
                }
            }
            if (abutments != null && !abutments.isEmpty()) {
                for (var entry : abutments.ground().entrySet()) {
                    Cell c = entry.getKey();
                    Ground g = entry.getValue();
                    int top = abutments.columnTop(c);
                    Sample soil = site.probe(c, g.y());
                    if (soil.kind() != Kind.SUPPORT_GROUND || !g.state().equals(soil.state()))
                        throw new Problem("terrain_changed", c);
                    for (int y = g.y() + 1; y < top; y++) {
                        Sample open = site.probe(c, y);
                        if (open.kind() != Kind.AIR)
                            throw new Problem(open.kind() == Kind.WATER_SOURCE || open.kind() == Kind.FLOWING_WATER
                                ? "pier_water" : "pier_blocked", c);
                    }
                }
            }
            for (var entry : water.entrySet()) {
                String[] parts = entry.getKey().split(",");
                Cell c = new Cell(Integer.parseInt(parts[0]), Integer.parseInt(parts[2]));
                int y = Integer.parseInt(parts[1]);
                Sample s = site.probe(c, y);
                if (s.kind() != Kind.WATER_SOURCE || !entry.getValue().equals(s.state()))
                    throw new Problem("terrain_changed", c);
            }
            for (var station : layout.stations) for (Cell c : station.cap)
                for (int y = layout.bottom(c); y < layout.top(c); y++) {
                    if (site.probe(c, y).kind() != Kind.AIR) throw new Problem("pier_blocked", c);
                }
            BridgeApproachPlanner.approachVerify(approach, site);
        }

        /**
         * Redo admission for remaining writes. Upper-only remainders still require intact supports.
         */
        void admit(Land site, Looking world, Collection<Write> remaining) {
            var need = new HashSet<String>();
            for (Write w : remaining) need.add(w.x() + "," + w.y() + "," + w.z());
            BridgeApproachPlanner.approachAdmit(approach, site, world, remaining, need);
            boolean anyApproach = remaining.stream().anyMatch(this::isApproachWrite);
            boolean anyUpper = remaining.stream().anyMatch(w ->
                !isApproachWrite(w) && rank(w) == 2);
            for (Write w : remaining) {
                if (isApproachWrite(w)) continue;
                if (rank(w) == 2) continue;
                Cell c = new Cell(w.x(), w.z());
                if (abutments != null && abutments.containsBody(c, w.y())) {
                    if (!abutmentGroundMatches(site, c)) throw new Problem("terrain_changed", c);
                    if (!supportedOrScheduled(world, need, abutments.material(), c,
                        abutments.ground().get(c).y() + 1, w.y()))
                        throw new Problem("terrain_changed", c);
                    continue;
                }
                if (w.y() < layout.bottom(w)) {
                    if (!groundMatches(site, c)) throw new Problem("terrain_changed", c);
                    if (!supportedOrScheduled(world, need, pierMaterial, c, ground.get(c).y + 1, w.y()))
                        throw new Problem("terrain_changed", c);
                } else {
                    Station station = stationForCap(c);
                    if (station == null) throw new Problem("pier_blocked", c);
                    for (Cell foot : station.feet) {
                        if (!groundMatches(site, foot)) throw new Problem("terrain_changed", foot);
                        int start = ground.get(foot).y + 1;
                        if (!supportedOrScheduled(world, need, pierMaterial, foot, start, layout.bottom(foot)))
                            throw new Problem("terrain_changed", foot);
                    }
                }
            }
            // Upper-only redo still needs intact supports — but not when approach remainders
            // are part of this redo (slab-only top==bottom would otherwise false-trigger).
            boolean onlyUpper = anyUpper && !anyApproach && remaining.stream()
                .filter(w -> !isApproachWrite(w))
                .allMatch(w -> rank(w) == 2);
            if (onlyUpper && !structureIntact(site, world)) throw new Problem("terrain_changed",
                problemCell());
            boolean needsShafts = remaining.stream().noneMatch(w ->
                    isApproachWrite(w)
                        || (abutments != null && abutments.containsBody(new Cell(w.x(), w.z()), w.y()))
                        || w.y() < layout.bottom(w))
                && remaining.stream().anyMatch(w -> !isApproachWrite(w) && w.y() < layout.top(w));
            if (needsShafts && !supportsIntact(site, world)) throw new Problem("terrain_changed",
                problemCell());
        }

        private boolean isApproachWrite(Write w) {
            return approach != null && !approach.isEmpty()
                && (approach.isFill(w) || approach.isSurface(w) || approach.isCut(w));
        }

        private Cell problemCell() {
            if (!layout.stations.isEmpty()) return layout.stations.getFirst().feet().iterator().next();
            if (abutments != null && !abutments.isEmpty())
                return abutments.ground().keySet().iterator().next();
            if (approach != null && !approach.isEmpty() && !approach.ground().isEmpty())
                return approach.ground().keySet().iterator().next();
            return new Cell(0, 0);
        }

        private boolean supportedOrScheduled(Looking world, Set<String> need, String material,
                                             Cell foot, int from, int toExclusive) {
            for (int y = from; y < toExclusive; y++) {
                if (material.equals(world.block(foot, y))) continue;
                if (need.contains(foot.x + "," + y + "," + foot.z)) continue;
                return false;
            }
            return true;
        }

        Station stationForCap(Cell c) {
            for (Station station : layout.stations) if (station.cap.contains(c)) return station;
            return null;
        }

        boolean safe(Land site, Cell c, int y) {
            return safe(site, c, y, (cc, yy) -> null);
        }

        boolean safe(Land site, Cell c, int y, Looking world) {
            // Approach identity before pier Y-band (fill may sit below layout.bottom).
            if (approach != null && !approach.isEmpty()
                && approach.isApproach(c.x(), y, c.z())) {
                // Fill must still be air; flush pave may overwrite existing ground at surface Y.
                if (approach.isFill(c.x(), y, c.z()) && !clearance(site, c, y)) return false;
                return BridgeApproachPlanner.approachSafe(approach, site, c, y, world);
            }

            if (abutments != null && abutments.containsBody(c, y)) {
                if (!clearance(site, c, y)) return false;
                if (!abutmentGroundMatches(site, c)) return false;
                return abutmentContinuous(world, c, abutments.ground().get(c).y() + 1, y);
            }
            if (y >= layout.top(c)) return true;
            if (!clearance(site, c, y)) return false;
            Ground g = ground.get(c);
            if (y < layout.bottom(c)) {
                if (g == null) {
                    return (stationForCap(c) != null || isPierFootingAdjacent(c, y))
                        && structureIntact(site, world);
                }
                if (!groundMatches(site, c)) return false;
                return pierContinuous(world, c, g.y + 1, y);
            }
            for (var station : layout.stations) if (station.cap.contains(c)) {
                if (!feetGroundOk(site, station)) return false;
                for (Cell foot : station.feet) {
                    Ground base = ground.get(foot);
                    if (!pierContinuous(world, foot, base.y + 1, layout.bottom(foot))) return false;
                }
                return true;
            }
            return false;
        }
    }

    static Snapshot append(Layout layout, Land site, Map<Role,String> palette, List<Write> writes,
                           boolean allowWater, ProbeBudget budget) {
        return append(layout, site, palette, writes, allowWater, budget, false, null);
    }

    static Snapshot append(Layout layout, Land site, Map<Role,String> palette, List<Write> writes,
                           boolean allowWater, ProbeBudget budget, boolean freeBuild,
                           List<String> warnings) {
        Objects.requireNonNull(budget, "budget");
        var ground = new LinkedHashMap<Cell,Ground>();
        var water = new LinkedHashMap<String,String>();
        var keptStations = new ArrayList<Station>(layout.stations.size());
        int caps = 0, piers = 0, wet = 0;
        String pierMaterial = palette.get(Role.PIER);
        String capMaterial = palette.get(Role.PIER_CAP);
        StringBuilder evidence = new StringBuilder();
        evidence.append(allowWater ? "water-1|" : "land-1.2b2|");
        for (Station station : layout.stations) {
            var stationWrites = new ArrayList<Write>();
            var stationGround = new LinkedHashMap<Cell, Ground>();
            var stationWater = new LinkedHashMap<String, String>();
            int stationCaps = 0, stationPiers = 0, stationWet = 0;
            try {
                for (Cell c : station.cap) {
                    if (writes.size() + stationWrites.size() + layout.top(c) - layout.bottom(c) > MAX_WRITES)
                        throw new Problem("budget", c);
                    for (int y = layout.bottom(c); y < layout.top(c); y++) {
                        budget.read(c);
                        Sample s = site.probe(c, y);
                        if (s.kind() != Kind.AIR && s.kind() != Kind.SUPPORT_GROUND) {
                            if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER)
                                throw new Problem("pier_water", c, y, s.state());
                            throw new Problem("pier_blocked", c, y, s.state());
                        }
                        site.checkReachable(c.x, c.z, y);
                        stationWrites.add(new Write(c.x, y, c.z, capMaterial));
                        stationCaps++;
                    }
                    site.checkColumn(c.x, c.z, layout.bottom(c), layout.top(c));
                }
                for (Cell c : station.feet) {
                    budget.column(c);
                    int bottom = layout.bottom(c);
                    int[] wetFlag = {0};
                    var found = EngineeringTerrainService.findEngineeringGroundY(bottom - 1, bottom - 1 - MAX_DEPTH, y -> {
                        budget.read(c);
                        Sample s = site.probe(c, y);
                        return switch (s.kind()) {
                            case AIR -> false;
                            case WATER_SOURCE, FLOWING_WATER -> {
                                if (!allowWater) throw new Problem("pier_water", c, y, s.state());
                                stationWater.put(c.x + "," + y + "," + c.z, s.state());
                                wetFlag[0] = 1;
                                yield false;
                            }
                            case SUPPORT_GROUND -> {
                                stationGround.put(c, new Ground(y, s.state()));
                                yield true;
                            }
                            case PROTECTED -> throw new Problem("pier_blocked", c, y, s.state());
                            case UNAVAILABLE -> throw new Problem("chunk", c, y, s.state());
                        };
                    });
                    int start = found.orElseThrow(() -> new Problem("no_ground", c)) + 1;
                    if (start > bottom) throw new Problem("pier_blocked", c, bottom - 1, "ground_at_pier_top");
                    int height = bottom - start;
                    if (writes.size() + stationWrites.size() + height > MAX_WRITES) throw new Problem("budget", c);
                    for (int y = start; y < bottom; y++) {
                        budget.read(c);
                        Sample s = site.probe(c, y);
                        switch (s.kind()) {
                            case AIR -> { }
                            case WATER_SOURCE, FLOWING_WATER -> {
                                if (!allowWater) throw new Problem("pier_water", c, y, s.state());
                                stationWater.putIfAbsent(c.x + "," + y + "," + c.z, s.state());
                                wetFlag[0] = 1;
                            }
                            default -> throw new Problem("pier_blocked", c, y, s.state());
                        }
                        site.checkReachable(c.x, c.z, y);
                    }
                    for (int y = start; y < bottom; y++) {
                        if (stationWater.containsKey(c.x + "," + y + "," + c.z)) continue;
                        site.checkColumn(c.x, c.z, y, y + 1);
                    }
                    for (int y = start; y < bottom; y++) stationWrites.add(new Write(c.x, y, c.z, pierMaterial));
                    stationPiers += height;
                    if (wetFlag[0] != 0) stationWet++;
                }
            } catch (RuntimeException e) {
                if (!freeBuild || BridgePlanner.isHardFailure(e)) throw e;
                BridgePlanner.addWarning(warnings, "warn_free_build_piers_skipped");
                continue;
            }
            keptStations.add(station);
            evidence.append(station.cap);
            if (!layout.levels.isEmpty()) for (Cell c : station.cap) evidence.append(layout.levels.get(c));
            writes.addAll(stationWrites);
            ground.putAll(stationGround);
            water.putAll(stationWater);
            caps += stationCaps;
            piers += stationPiers;
            wet += stationWet;
        }
        Layout effectiveLayout = keptStations.size() == layout.stations.size()
            ? layout
            : filterLayout(layout, keptStations);
        String hash = UUID.nameUUIDFromBytes(evidence.append(ground).append(water).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        return new Snapshot(effectiveLayout, Map.copyOf(ground), Map.copyOf(water), pierMaterial, capMaterial,
            allowWater, hash, caps, piers, wet, water.size());
    }

    private static Layout filterLayout(Layout layout, List<Station> keptStations) {
        if (layout.levels.isEmpty()) return new Layout(layout.top, layout.bottom, keptStations);
        var keptLevels = new LinkedHashMap<Cell, CapLevel>();
        for (Station s : keptStations) {
            for (Cell c : s.cap) {
                CapLevel lvl = layout.levels.get(c);
                if (lvl != null) keptLevels.put(c, lvl);
            }
        }
        return new Layout(layout.top, layout.bottom, keptStations, keptLevels);
    }

    static Snapshot append(Layout layout, Land site, Map<Role,String> palette, List<Write> writes,
                           boolean allowWater) {
        return append(layout, site, palette, writes, allowWater, new ProbeBudget());
    }

    static Snapshot append(Layout layout, Land site, Map<Role,String> palette, List<Write> writes) {
        return append(layout, site, palette, writes, false);
    }

    /** Adds symmetrical flared Y-pier arms beneath pier caps when {@link Pier#Y} is selected. */
    static void appendYBranches(Design design, Snapshot snapshot, Land site, Map<Role, String> palette,
                                List<Write> writes, Map<Write, Role> roles, ProbeBudget budget) {
        var spec = design.section().support();
        if (spec == null || spec.type() != Pier.Y || snapshot == null || snapshot.layout().stations().isEmpty()) return;
        String pierMat = palette.get(Role.PIER);
        if (pierMat == null || pierMat.isBlank()) return;
        var occupied = new HashSet<String>(writes.size() * 2);
        for (Write w : writes) occupied.add(w.x() + "," + w.y() + "," + w.z());

        for (Station station : snapshot.layout().stations()) {
            if (station.feet().isEmpty() || station.cap().size() <= station.feet().size()) continue;
            int minHeight = Integer.MAX_VALUE;
            double cx = 0, cz = 0;
            for (Cell f : station.feet()) {
                cx += f.x();
                cz += f.z();
                Ground g = snapshot.ground().get(f);
                if (g == null) { minHeight = 0; break; }
                minHeight = Math.min(minHeight, snapshot.layout().bottom(f) - g.y() - 1);
            }
            if (minHeight < 3) continue;
            cx /= station.feet().size();
            cz /= station.feet().size();
            int branchH = Math.min(4, Math.min(minHeight - 1, Math.max(2, (spec.capWidth() - spec.width() + 1) / 2)));
            double maxDist = 0.0;
            for (Cell c : station.cap()) {
                if (station.feet().contains(c)) continue;
                maxDist = Math.max(maxDist, Math.hypot(c.x() - cx, c.z() - cz));
            }
            if (maxDist < 0.5) continue;
            for (Cell c : station.cap()) {
                if (station.feet().contains(c)) continue;
                double d = Math.hypot(c.x() - cx, c.z() - cz);
                double frac = 1.0 - Math.clamp(d / maxDist, 0.0, 1.0);
                int drop = Math.max(1, (int) Math.round(1 + frac * (branchH - 1)));
                int capBottom = snapshot.layout().bottom(c);
                for (int k = 1; k <= drop; k++) {
                    int y = capBottom - k;
                    String key = c.x() + "," + y + "," + c.z();
                    if (occupied.contains(key)) continue;
                    if (writes.size() >= MAX_WRITES) return;
                    budget.read(c);
                    Sample s = site.probe(c, y);
                    if (s.kind() != Kind.AIR) break;
                    try {
                        site.checkReachable(c.x(), c.z(), y);
                        site.checkColumn(c.x(), c.z(), y, y + 1);
                    } catch (RuntimeException blocked) {
                        break;
                    }
                    Write w = new Write(c.x(), y, c.z(), pierMat);
                    writes.add(w);
                    roles.put(w, Role.PIER);
                    occupied.add(key);
                }
            }
        }
    }

    /**
     * Dependency waves over the immutable plan index space:
     * abutments → approach CUT (top-down) → approach fill → approach surface → pier → caps → upper.
     * Every write index appears in exactly one wave (hard invariant).
     */
    static List<List<Integer>> waves(BridgePlacementPlan plan) {
        var base = structuralWaves(plan);
        if (plan.count(Role.TRACK) == 0 && plan.count(Role.RAILING) == 0 && plan.count(Role.TOWER) == 0
                && plan.count(Role.STAY) == 0 && plan.count(Role.ROOF) == 0
                && plan.count(Role.COVER_POST) == 0 && plan.count(Role.LIGHT) == 0) return base;
        var posts = new ArrayList<Integer>();
        var roof = new ArrayList<Integer>();
        var towers = new ArrayList<Integer>();
        var stays = new ArrayList<Integer>();
        var hangers = new ArrayList<Integer>();
        var layers = new ArrayList<List<Integer>>();
        var lights = new ArrayList<Integer>();
        var rails = new ArrayList<Integer>();
        for (var wave : base) {
            var structure = new ArrayList<Integer>();
            for (int index : wave) {
                var role = plan.roles().get(plan.writes().get(index));
                if (role == Role.TOWER || role == Role.ANCHORAGE) towers.add(index);
                else if (role == Role.STAY || role == Role.MAIN_CABLE) stays.add(index);
                else if (role == Role.HANGER) hangers.add(index);
                else if (role == Role.COVER_POST) posts.add(index);
                else if (role == Role.ROOF) roof.add(index);
                else if (role == Role.LIGHT) lights.add(index);
                else if (role == Role.RAILING || role == Role.TRACK) rails.add(index);
                else structure.add(index);
            }
            if (!structure.isEmpty()) layers.add(List.copyOf(structure));
        }
        if (!towers.isEmpty()) layers.add(List.copyOf(towers));
        if (!stays.isEmpty()) layers.add(List.copyOf(stays));
        if (!hangers.isEmpty()) layers.add(List.copyOf(hangers));
        if (!posts.isEmpty()) layers.add(List.copyOf(posts));
        if (!roof.isEmpty()) layers.add(List.copyOf(roof));
        if (!rails.isEmpty()) layers.add(List.copyOf(rails));
        if (!lights.isEmpty()) layers.add(List.copyOf(lights));
        assertWaveCover(plan.writes().size(), layers);
        return List.copyOf(layers);
    }

    private static List<List<Integer>> structuralWaves(BridgePlacementPlan plan) {
        Snapshot snap = plan.terrain();
        List<Write> writes = plan.writes();
        if (snap == null) {
            var all = new ArrayList<Integer>(writes.size());
            for (int i = 0; i < writes.size(); i++) all.add(i);
            return List.of(all);
        }
        var layers = new ArrayList<List<Integer>>();
        var ap = snap.approach();
        int maxAbut = 0;
        for (Write w : writes) maxAbut = Math.max(maxAbut, snap.abutmentLayer(w));
        for (int h = 1; h <= maxAbut; h++) {
            var wave = new ArrayList<Integer>();
            for (int i = 0; i < writes.size(); i++)
                if (snap.abutmentLayer(writes.get(i)) == h) wave.add(i);
            if (!wave.isEmpty()) layers.add(wave);
        }
        // Formal CUT AIR — top-down (high Y first); before fill/surface.
        if (ap != null && !ap.isEmpty()) {
            var cuts = new ArrayList<Integer>();
            for (int i = 0; i < writes.size(); i++)
                if (ap.isCut(writes.get(i))) cuts.add(i);
            cuts.sort((a, b) -> Integer.compare(writes.get(b).y(), writes.get(a).y()));
            if (!cuts.isEmpty()) layers.add(cuts);
        }
        int maxApproach = 0;
        for (Write w : writes) maxApproach = Math.max(maxApproach, snap.approachFillLayer(w));
        for (int h = 1; h <= maxApproach; h++) {
            var wave = new ArrayList<Integer>();
            for (int i = 0; i < writes.size(); i++)
                if (snap.approachFillLayer(writes.get(i)) == h) wave.add(i);
            if (!wave.isEmpty()) layers.add(wave);
        }
        // Approach surfaces after fill, before pier/cap/upper — sharing the deck upper wave
        // makes stageReady require structureIntact (surfaces not yet placed) and abort.
        var approachSurfaces = new ArrayList<Integer>();
        if (ap != null && !ap.isEmpty()) {
            for (int i = 0; i < writes.size(); i++)
                if (ap.isSurface(writes.get(i))) approachSurfaces.add(i);
            if (!approachSurfaces.isEmpty()) layers.add(approachSurfaces);
        }
        int maxLayer = 0;
        for (Write w : writes) maxLayer = Math.max(maxLayer, snap.pierLayer(w));
        for (int h = 1; h <= maxLayer; h++) {
            var wave = new ArrayList<Integer>();
            for (int i = 0; i < writes.size(); i++)
                if (snap.pierLayer(writes.get(i)) == h) wave.add(i);
            if (!wave.isEmpty()) layers.add(wave);
        }
        var caps = new ArrayList<Integer>();
        var upper = new ArrayList<Integer>();
        for (int i = 0; i < writes.size(); i++) {
            if (snap.abutmentLayer(writes.get(i)) > 0) continue;
            if (snap.approachFillLayer(writes.get(i)) > 0) continue;
            if (snap.pierLayer(writes.get(i)) > 0) continue;
            if (ap != null && !ap.isEmpty() && ap.isCut(writes.get(i))) continue;
            if (ap != null && !ap.isEmpty() && ap.isSurface(writes.get(i))) continue;
            int rank = snap.rank(writes.get(i));
            if (rank == 1) caps.add(i);
            else upper.add(i);
        }
        if (!caps.isEmpty()) layers.add(caps);
        if (!upper.isEmpty()) layers.add(upper);
        assertWaveCover(writes.size(), layers);
        return List.copyOf(layers);
    }

    /** Every plan index appears exactly once — no silent dump wave. */
    static void assertWaveCover(int writeCount, List<List<Integer>> layers) {
        boolean[] seen = new boolean[writeCount];
        int covered = 0;
        for (List<Integer> wave : layers) {
            for (int i : wave) {
                if (i < 0 || i >= writeCount || seen[i])
                    throw new IllegalStateException("wave_cover");
                seen[i] = true;
                covered++;
            }
        }
        if (covered != writeCount) throw new IllegalStateException("wave_cover");
    }
}
