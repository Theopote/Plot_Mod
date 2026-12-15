package com.plot.plugin.bridge;

import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.plot.plugin.bridge.SlabPlanner.MAX_WRITES;

/** Bounded horizontal layout, followed by explicit, client-thread terrain capture. */
final class BridgeSupports {
    static final int MAX_COLUMNS = 256, MAX_DEPTH = 96, READ_LIMIT = 12288;

    enum Kind { AIR, WATER_SOURCE, FLOWING_WATER, SUPPORT_GROUND, PROTECTED, UNAVAILABLE }

    record Cell(int x, int z) {}
    record Ground(int y, String state) {}
    record Sample(Kind kind, String state) {
        static Sample air() { return new Sample(Kind.AIR, null); }
        static Sample of(Kind kind, String state) { return new Sample(kind, state); }
    }
    record Station(Set<Cell> cap, Set<Cell> feet) {}
    record Layout(int top, int bottom, List<Station> stations) {}
    static final class Problem extends IllegalArgumentException {
        final Cell cell;
        Problem(String code, Cell cell) { super(code); this.cell = cell; }
    }

    /** Classifies one column cell. Never uses null to mean air, fluid, and unknown together. */
    interface Land extends SlabPlanner.Site {
        Sample probe(Cell c, int y);
    }

    /** Observed world contents for continuity; null/air-like means empty. */
    @FunctionalInterface
    interface Looking {
        String block(Cell c, int y);
    }

    /** Short-lived reuse of station foot checks within one construction batch. */
    static final class Batch {
        private final IdentityHashMap<Station, Boolean> feet = new IdentityHashMap<>();
        void clear() { feet.clear(); }
    }

    static boolean active(Design d) {
        return d.section().support() != null && d.section().spans(d.alignment()) > 1;
    }

    static boolean allowWater(Design d) {
        return active(d) && d.section().support().allowWater();
    }

    private static Set<Cell> rectangle(Design d, int i, double offset, int width, int depth) {
        var cells = new LinkedHashSet<Cell>();
        SlabPlanner.support(d, i, d.section().spans(d.alignment()), offset, width, depth,
            (z, start, end) -> {
                for (int x = start; x < end; x++) cells.add(new Cell(x,z));
            });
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
        int n = s.spans(d.alignment());
        int top = (int)(d.elevation() - s.thickness() - s.girderHeight());
        if (spec.capWidth() > s.width() || d.alignment().length()/n <= spec.capDepth())
            throw new IllegalArgumentException("pier_overlap");
        int columns = spec.type() == Pier.DOUBLE ? 2 : 1;
        if ((long)(n-1)*columns*spec.width()*spec.depth() > MAX_COLUMNS)
            throw new IllegalArgumentException("terrain_budget");
        var allCaps = new HashSet<Cell>();
        var stations = new ArrayList<Station>();
        int samples = 0;
        for (int i=1; i<n; i++) {
            var cap = rectangle(d,i,0,spec.capWidth(),spec.capDepth());
            separate(allCaps,cap);
            allCaps.addAll(cap);
            for (var bearing : bearings)
                if (Collections.disjoint(cap,bearing)) throw new Problem("contact",cap.iterator().next());
            var feet = new LinkedHashSet<Cell>();
            for (int j=0;j<columns;j++) {
                double u = (j-.5)*spec.spacing();
                var foot = rectangle(d,i,u,spec.width(),spec.depth());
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
                    boolean allowWater, String digest, int caps, int piers, int wetColumns, int waterBlocks) {
        Snapshot(Layout layout, Map<Cell,Ground> ground, String digest, int caps, int piers) {
            this(layout, ground, Map.of(), "", false, digest, caps, piers, 0, 0);
        }

        Key bind(Key base) {
            return new Key(base.project(),base.bridge(),base.revision(),base.world(),base.dimension(),
                base.session(),base.projection(),base.terrain()+"/"+digest,base.materials(),base.algorithm(),base.policy());
        }

        String waterAt(int x, int y, int z) {
            return water.get(x + "," + y + "," + z);
        }

        int rank(Write w) {
            if (w.y() < layout.bottom) return 0;
            if (w.y() < layout.top) return 1;
            return 2;
        }

        private boolean clearance(Land site, Cell c, int y) {
            Sample s = site.probe(c, y);
            return switch (s.kind()) {
                case AIR -> true;
                case WATER_SOURCE -> allowWater && waterAt(c.x, y, c.z) != null
                    && waterAt(c.x, y, c.z).equals(s.state());
                default -> false;
            };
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
            return from <= toExclusive;
        }

        private boolean feetOk(Land site, Station station, Batch batch) {
            if (batch != null) {
                Boolean cached = batch.feet.get(station);
                if (cached != null) return cached;
            }
            boolean ok = true;
            for (Cell foot : station.feet) {
                if (!groundMatches(site, foot)) { ok = false; break; }
            }
            if (batch != null) batch.feet.put(station, ok);
            return ok;
        }

        void verify(Land site) {
            for (var entry : ground.entrySet()) {
                Cell c = entry.getKey();
                Ground g = entry.getValue();
                Sample soil = site.probe(c, g.y);
                if (soil.kind() != Kind.SUPPORT_GROUND || !g.state.equals(soil.state))
                    throw new Problem("terrain_changed", c);
                for (int y = g.y + 1; y < layout.bottom; y++) {
                    Sample open = site.probe(c, y);
                    if (open.kind() == Kind.AIR) continue;
                    if (allowWater && open.kind() == Kind.WATER_SOURCE) {
                        String expected = waterAt(c.x, y, c.z);
                        if (expected != null && expected.equals(open.state())) continue;
                    }
                    throw new Problem(open.kind() == Kind.WATER_SOURCE || open.kind() == Kind.FLOWING_WATER
                        ? "pier_water" : "pier_blocked", c);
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
                for (int y = layout.bottom; y < layout.top; y++) {
                    if (site.probe(c, y).kind() != Kind.AIR) throw new Problem("pier_blocked", c);
                }
        }

        /** Full redo / remaining lower-structure admission. Already-matching targets are ignored. */
        void admit(Land site, Looking world, Collection<Write> remaining) {
            var need = new HashSet<String>();
            for (Write w : remaining) {
                if (w.y() >= layout.top) continue;
                need.add(w.x() + "," + w.y() + "," + w.z());
            }
            for (Write w : remaining) {
                if (w.y() >= layout.top) continue;
                Cell c = new Cell(w.x(), w.z());
                if (w.y() < layout.bottom) {
                    if (!groundMatches(site, c)) throw new Problem("terrain_changed", c);
                    if (!supportedOrScheduled(world, need, c, ground.get(c).y + 1, w.y()))
                        throw new Problem("terrain_changed", c);
                } else {
                    Station station = stationForCap(c);
                    if (station == null) throw new Problem("pier_blocked", c);
                    for (Cell foot : station.feet) {
                        if (!groundMatches(site, foot)) throw new Problem("terrain_changed", foot);
                        int start = ground.get(foot).y + 1;
                        if (!supportedOrScheduled(world, need, foot, start, layout.bottom))
                            throw new Problem("terrain_changed", foot);
                    }
                }
            }
        }

        private boolean supportedOrScheduled(Looking world, Set<String> need, Cell foot, int from, int toExclusive) {
            for (int y = from; y < toExclusive; y++) {
                if (pierMaterial.equals(world.block(foot, y))) continue;
                if (need.contains(foot.x + "," + y + "," + foot.z)) continue;
                return false;
            }
            return true;
        }

        private Station stationForCap(Cell c) {
            for (Station station : layout.stations) if (station.cap.contains(c)) return station;
            return null;
        }

        boolean safe(Land site, Cell c, int y) {
            return safe(site, c, y, (cc, yy) -> null, null);
        }

        boolean safe(Land site, Cell c, int y, Looking world, Batch batch) {
            if (y >= layout.top) return true;
            if (!clearance(site, c, y)) return false;
            Ground g = ground.get(c);
            if (y < layout.bottom) {
                if (g == null || !groundMatches(site, c)) return false;
                return pierContinuous(world, c, g.y + 1, y);
            }
            for (var station : layout.stations) if (station.cap.contains(c)) {
                if (!feetOk(site, station, batch)) return false;
                for (Cell foot : station.feet) {
                    Ground base = ground.get(foot);
                    if (!pierContinuous(world, foot, base.y + 1, layout.bottom)) return false;
                }
                return true;
            }
            return false;
        }
    }

    static Snapshot append(Layout layout, Land site, Map<Role,String> palette, List<Write> writes,
                           boolean allowWater) {
        var ground = new LinkedHashMap<Cell,Ground>();
        var water = new LinkedHashMap<String,String>();
        int[] reads = {0};
        int caps = 0, piers = 0, wet = 0;
        String pierMaterial = palette.get(Role.PIER);
        StringBuilder evidence = new StringBuilder();
        evidence.append(allowWater ? "water-1|" : "land-1.2b2|");
        for (Station station : layout.stations) {
            evidence.append(station.cap);
            for (Cell c : station.cap) {
                if (writes.size()+layout.top-layout.bottom > MAX_WRITES) throw new Problem("budget",c);
                for (int y=layout.bottom;y<layout.top;y++) {
                    if (++reads[0] > READ_LIMIT) throw new Problem("terrain_budget",c);
                    Sample s = site.probe(c, y);
                    if (s.kind() != Kind.AIR) {
                        if (s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER)
                            throw new Problem("pier_water", c);
                        throw new Problem("pier_blocked", c);
                    }
                    writes.add(new Write(c.x,y,c.z,palette.get(Role.PIER_CAP)));
                    caps++;
                }
                site.checkColumn(c.x,c.z,layout.bottom,layout.top);
            }
            for (Cell c : station.feet) {
                int bottom = layout.bottom;
                int[] wetFlag = {0};
                var found = EngineeringTerrainService.findEngineeringGroundY(bottom-1,bottom-1-MAX_DEPTH,y -> {
                    if (++reads[0] > READ_LIMIT) throw new Problem("terrain_budget",c);
                    Sample s = site.probe(c, y);
                    return switch (s.kind()) {
                        case AIR -> false;
                        case WATER_SOURCE -> {
                            if (!allowWater) throw new Problem("pier_water", c);
                            water.put(c.x + "," + y + "," + c.z, s.state());
                            wetFlag[0] = 1;
                            yield false;
                        }
                        case FLOWING_WATER -> throw new Problem("pier_water", c);
                        case SUPPORT_GROUND -> {
                            ground.put(c, new Ground(y, s.state()));
                            yield true;
                        }
                        case PROTECTED -> throw new Problem("pier_blocked", c);
                        case UNAVAILABLE -> throw new Problem("chunk", c);
                    };
                });
                int start = found.orElseThrow(() -> new Problem("no_ground",c)) + 1;
                if (start >= bottom) throw new Problem("pier_blocked",c);
                int height = bottom-start;
                if (writes.size()+height > MAX_WRITES) throw new Problem("budget",c);
                for (int y = start; y < bottom; y++) {
                    if (++reads[0] > READ_LIMIT) throw new Problem("terrain_budget",c);
                    Sample s = site.probe(c, y);
                    switch (s.kind()) {
                        case AIR -> { }
                        case WATER_SOURCE -> {
                            if (!allowWater) throw new Problem("pier_water", c);
                            water.putIfAbsent(c.x + "," + y + "," + c.z, s.state());
                            wetFlag[0] = 1;
                        }
                        case FLOWING_WATER -> throw new Problem("pier_water", c);
                        default -> throw new Problem("pier_blocked", c);
                    }
                }
                // Dry segments still use the ordinary restorable check; water cells are scoped separately.
                if (!allowWater || water.keySet().stream().noneMatch(k -> k.startsWith(c.x + ",") && k.endsWith("," + c.z)))
                    site.checkColumn(c.x, c.z, start, bottom);
                else {
                    for (int y = start; y < bottom; y++) {
                        if (water.containsKey(c.x + "," + y + "," + c.z)) continue;
                        site.checkColumn(c.x, c.z, y, y + 1);
                    }
                }
                for (int y=start;y<bottom;y++) writes.add(new Write(c.x,y,c.z,pierMaterial));
                piers += height;
                if (wetFlag[0] != 0) wet++;
            }
        }
        String hash = UUID.nameUUIDFromBytes(evidence.append(ground).append(water).toString()
            .getBytes(StandardCharsets.UTF_8)).toString();
        return new Snapshot(layout, Map.copyOf(ground), Map.copyOf(water), pierMaterial, allowWater,
            hash, caps, piers, wet, water.size());
    }

    static Snapshot append(Layout layout, Land site, Map<Role,String> palette, List<Write> writes) {
        return append(layout, site, palette, writes, false);
    }
}
