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
    record Cell(int x, int z) {}
    record Ground(int y, String state) {}
    record Station(Set<Cell> cap, Set<Cell> feet) {}
    record Layout(int top, int bottom, List<Station> stations) {}
    static final class Problem extends IllegalArgumentException {
        final Cell cell;
        Problem(String code, Cell cell) { super(code); this.cell = cell; }
    }

    interface Land extends SlabPlanner.Site {
        // null denotes ordinary air. Only verified dry ground may return a state.
        String surface(Cell c, int y);
    }

    static boolean active(Design d) {
        return d.section().support() != null && d.section().spans(d.alignment()) > 1;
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
                // Very short skew columns can still meet at a vertical edge.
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

    record Snapshot(Layout layout, Map<Cell,Ground> ground, String digest, int caps, int piers) {
        Key bind(Key base) {
            return new Key(base.project(),base.bridge(),base.revision(),base.world(),base.dimension(),
                base.session(),base.projection(),base.terrain()+"/"+digest,base.materials(),base.algorithm(),base.policy());
        }

        void verify(Land site) {
            for (var entry : ground.entrySet()) {
                Cell c = entry.getKey();
                Ground g = entry.getValue();
                if (!g.state.equals(site.surface(c,g.y))) throw new Problem("terrain_changed",c);
                for (int y=g.y+1;y<layout.bottom;y++) empty(site,c,y);
            }
            for (var station : layout.stations) for (Cell c : station.cap)
                for (int y=layout.bottom;y<layout.top;y++) empty(site,c,y);
        }

        boolean safe(Land site, Cell c, int y) {
            if (y >= layout.top) return true;
            if (site.surface(c,y) != null) return false;
            Ground g = ground.get(c);
            if (y < layout.bottom) return g != null && g.state.equals(site.surface(c,g.y));
            for (var station : layout.stations) if (station.cap.contains(c)) {
                for (Cell foot : station.feet) {
                    Ground base = ground.get(foot);
                    if (!base.state.equals(site.surface(foot,base.y))) return false;
                }
                return true;
            }
            return false;
        }
    }

    private static void empty(Land site, Cell c, int y) {
        if (site.surface(c,y) != null) throw new Problem("pier_blocked",c);
    }

    static Snapshot append(Layout layout, Land site, Map<Role,String> palette, List<Write> writes) {
        var ground = new LinkedHashMap<Cell,Ground>();
        int[] reads = {0};
        int caps = 0, piers = 0;
        StringBuilder evidence = new StringBuilder();
        for (Station station : layout.stations) {
            evidence.append(station.cap);
            for (Cell c : station.cap) {
                if (writes.size()+layout.top-layout.bottom > MAX_WRITES) throw new Problem("budget",c);
                for (int y=layout.bottom;y<layout.top;y++) {
                    if (++reads[0] > READ_LIMIT) throw new Problem("terrain_budget",c);
                    empty(site,c,y);
                    writes.add(new Write(c.x,y,c.z,palette.get(Role.PIER_CAP)));
                    caps++;
                }
                site.checkColumn(c.x,c.z,layout.bottom,layout.top);
            }
            for (Cell c : station.feet) {
                int bottom = layout.bottom;
                var found = EngineeringTerrainService.findEngineeringGroundY(bottom-1,bottom-1-MAX_DEPTH,y -> {
                    if (++reads[0] > READ_LIMIT) throw new Problem("terrain_budget",c);
                    String state = site.surface(c,y);
                    if (state == null) return false;
                    ground.put(c,new Ground(y,state));
                    return true;
                });
                int start = found.orElseThrow(() -> new Problem("no_ground",c)) + 1;
                if (start >= bottom) throw new Problem("pier_blocked",c);
                int height = bottom-start;
                if (writes.size()+height > MAX_WRITES) throw new Problem("budget",c);
                site.checkColumn(c.x,c.z,start,bottom);
                for (int y=start;y<bottom;y++) writes.add(new Write(c.x,y,c.z,palette.get(Role.PIER)));
                piers += height;
            }
        }
        String hash = UUID.nameUUIDFromBytes(evidence.append(ground).toString().getBytes(StandardCharsets.UTF_8)).toString();
        return new Snapshot(layout,Map.copyOf(ground),hash,caps,piers);
    }
}
