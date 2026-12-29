package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import java.util.*;

/** The same assertions are run by JUnit and the standalone offline runner. */
final class SlabChecks {
    static final String SURFACE = "minecraft:smooth_stone";
    static final String BODY = "minecraft:oak_log[axis=x]";
    static final UUID JOB = UUID.randomUUID();
    static final Design BASE = Design.draft("Slab");
    static final class Site implements SlabPlanner.Site {
        int columns;
        public String verifyMaterial(String value) {
            if (!Set.of(SURFACE, BODY).contains(value)) throw new IllegalArgumentException("material");
            return value;
        }
        public void checkColumn(int x, int z, int bottom, int top) {
            columns++;
            if (bottom < -64 || top > 320 || x < -500 || x > 500) throw new IllegalArgumentException("bounds");
        }
    }

    static Design design(double x, double z, double u, double v, double width, double depth) {
        return BASE.edit("slab", new Alignment(Space.WORLD_XZ, x, z, u, v), 64,
            new Section(Structure.BEAM_SLAB, 1, width, depth, Map.of(Role.DECK_SURFACE, SURFACE, Role.DECK_BODY, BODY)));
    }

    static Key key(Design d) {
        return new Key("P", d.id(), d.revision(), "world", "dim", "session", "projection",
            "flat", "palette", "slab", "checked");
    }

    static BridgePlacementPlan plan(Design d) {
        return SlabPlanner.plan(d, key(d), JOB, new Site());
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static void reject(String reason, Runnable op) {
        try {
            op.run();
            throw new AssertionError("accepted " + reason);
        } catch (IllegalArgumentException expected) {
            if (!reason.equals(expected.getMessage())) throw expected;
        }
    }

    static void axis(boolean x) {
        var p = plan(design(0, 0, x ? 17 : 0, x ? 0 : 17, 4, 2));
        check(p.writes().size() == 136);
        for (var w : p.writes()) {
            int along = x ? w.x() : w.z(), lateral = x ? w.z() : w.x();
            check(along >= 0 && along < 17 && lateral >= -2 && lateral < 2);
        }
    }

    record Cell(int x, int z) {}

    static void connected(BridgePlacementPlan p) {
        Set<Cell> cells = new HashSet<>();
        Map<Integer, IntSummaryStatistics> rows = new HashMap<>();
        for (Write w : p.writes()) {
            check(cells.add(new Cell(w.x(), w.z())));
            rows.computeIfAbsent(w.z(), z -> new IntSummaryStatistics()).accept(w.x());
        }
        for (var row : rows.values()) check(row.getMax() - row.getMin() + 1 == row.getCount());
        var q = new ArrayDeque<Cell>();
        q.add(cells.iterator().next());
        while (!q.isEmpty()) {
            Cell c = q.remove();
            if (!cells.remove(c)) continue;
            q.add(new Cell(c.x + 1, c.z));
            q.add(new Cell(c.x - 1, c.z));
            q.add(new Cell(c.x, c.z + 1));
            q.add(new Cell(c.x, c.z - 1));
        }
        check(cells.isEmpty());
    }

    static void angles() {
        for (double angle : new double[]{30, 45, 60, 11.37, 89.99, 131, 219.2, 318}) {
            double a = Math.toRadians(angle);
            var p = plan(design(0.25, -0.375, 50 * Math.cos(a), 50 * Math.sin(a), 3, 1));
            check(p.writes().size() >= 145);
            connected(p);
        }
    }

    static void reverse() {
        Random rng = new Random(42);
        for (int i = 0; i < 120; i++) {
            double x = rng.nextDouble() * 70 - 35, z = rng.nextDouble() * 70 - 35;
            int width = 1 + i % 7;
            var p = plan(design(x, z, -7.1, 9.5, width, 1));
            check(p.writes().equals(plan(design(-7.1, 9.5, x, z, width, 1)).writes()));
            connected(p);
        }
    }

    static void negative() {
        var p = plan(design(-7.5, -1.5, 2.1, -1.5, 1, 1));
        check(p.writes().size() == 11 && p.writes().getFirst().x() == -8 && p.writes().getLast().x() == 2);
        check(p.writes().stream().allMatch(w -> w.z() == -2));
    }

    static void widths() {
        for (int i = 1; i <= 8; i++) check(plan(design(-5, 0, 5, 0, i, 1)).writes().size() == 10 * i);
    }

    static void diagonal() {
        for (int i = 1; i <= 89; i++) {
            double a = Math.toRadians(i);
            connected(plan(design(0, 0, 80 * Math.cos(a), 80 * Math.sin(a), 1, 1)));
        }
    }

    static void layers() {
        for (int depth : new int[]{1, 2, 5}) {
            var p = plan(design(0, 0, 12, 0, 3, depth));
            check(p.writes().size() == 36 * depth);
            for (var w : p.writes()) check(w.y() >= 64 - depth && w.y() <= 63);
        }
    }

    static void palette() {
        for (int depth : new int[]{1, 2, 5}) {
            var p = plan(design(0, 1, 12, 9, 2, depth));
            var states = new HashMap<Cell, Set<Integer>>();
            for (var w : p.writes()) {
                check(w.state().equals(w.y() == 63 ? SURFACE : BODY));
                check(states.computeIfAbsent(new Cell(w.x(), w.z()), k -> new HashSet<>()).add(w.y()));
            }
            check(states.values().stream().allMatch(set -> set.size() == depth));
        }
    }

    static void holes() {
        connected(plan(design(-13.5, 26, 66.3, -53.8, 11, 1)));
        connected(plan(design(0.1, 0.2, 0.2, 0.3, 1, 1)));
    }

    static void materials() {
        for (String value : List.of("minecraft:air", "minecraft:water", "minecraft:sand", "minecraft:chest",
                "invalid:missing", "minecraft:oak_log[axis=q]")) {
            var s = new Section(Structure.BEAM_SLAB, 1, 2, 1, Map.of(Role.DECK_SURFACE, value, Role.DECK_BODY, BODY));
            reject("material", () -> plan(BASE.edit("bad", new Alignment(Space.WORLD_XZ, 0, 0, 1, 1), 64, s)));
        }
    }

    static void bounds() {
        Design d = design(0, 0, 8, 0, 2, 2);
        for (double y : new double[]{-63, 321}) reject("bounds", () -> plan(d.edit("bad", d.alignment(), y, d.section())));
        reject("bounds", () -> plan(design(490, 0, 510, 0, 1, 1)));
        reject("integer", () -> plan(design(0, 0, 8, 0, 1.5, 1)));
        reject("integer", () -> plan(design(0, 0, 8, 0, 1, 1.5)));
        reject("integer", () -> plan(d.edit("bad", d.alignment(), 60.5, d.section())));
        reject("single", () -> plan(d.edit("bad", d.alignment(), 64,
            new Section(Structure.BEAM_SLAB, 2, 1, 1, d.section().materials()))));
    }

    static void budget() {
        var site = new Site();
        for (Design d : List.of(design(0, 0, 2000, 2000, 8, 2), design(0, 0, 3000, 3000, 1, 1),
                design(0, 0, 500, 0, 30, 5))) {
            reject("budget", () -> SlabPlanner.plan(d, key(d), JOB, site));
        }
        check(site.columns == 0);
    }

    public static void main(String[] args) {
        axis(true); axis(false); angles(); reverse(); negative(); widths(); diagonal(); layers(); palette();
        holes(); materials(); bounds(); budget();
        System.out.println("B101-B113 passed (site fixture)");
    }
}
