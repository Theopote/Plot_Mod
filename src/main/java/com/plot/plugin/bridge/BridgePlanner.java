package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgePlacementPlan.*;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.bridge.SlabPlanner.Point;
import com.plot.plugin.bridge.SlabPlanner.Site;
import java.util.*;
import static com.plot.plugin.bridge.SlabPlanner.*;

/** One local section, swept along the sorted deck axis. Depth starts at the walking surface. */
public final class BridgePlanner {
    private BridgePlanner() {}

    record Band(double start, double width, double depth, double height, Role role) {}
    private record Sweep(Point[] polygon, int bottom, int top, Role role) {}

    static List<Band> bands(Section s, boolean cardinal) {
        var bands = new ArrayList<Band>();
        double w = s.width(), t = s.thickness();
        bands.add(new Band(0, w, 0, Math.min(t, 1), Role.DECK_SURFACE));
        if (t > 1) bands.add(new Band(0, w, 1, t - 1, Role.DECK_BODY));
        if (s.box() != null) {
            Box box = s.box();
            double u = (w - box.width()) / 2;
            if (cardinal) u = Math.floor(u);
            int h = box.height(), wall = box.wall();
            if (!box.hollow()) {
                bands.add(new Band(u, box.width(), t, h, Role.MAIN_GIRDER));
            } else {
                bands.add(new Band(u, box.width(), t, wall, Role.MAIN_GIRDER));
                bands.add(new Band(u, box.width(), t + h - wall, wall, Role.MAIN_GIRDER));
                bands.add(new Band(u, wall, t + wall, h - 2 * wall, Role.MAIN_GIRDER));
                bands.add(new Band(u + box.width() - wall, wall, t + wall, h - 2 * wall, Role.MAIN_GIRDER));
            }
        }
        if (s.twin() != null) {
            Twin beam = s.twin();
            double u = (w - beam.spacing() - beam.flange()) / 2;
            if (cardinal) u = Math.floor(u); // Shift the whole pair once, never each member.
            for (int i = 0; i < 2; i++) {
                double left = u + i * beam.spacing();
                bands.add(new Band(left, beam.flange(), t, 1, Role.MAIN_GIRDER));
                bands.add(new Band(left, beam.flange(), t + beam.height() - 1, 1, Role.MAIN_GIRDER));
                bands.add(new Band(left + (beam.flange() - beam.web()) / 2, beam.web(),
                    t + 1, beam.height() - 2, Role.MAIN_GIRDER));
            }
        }
        return bands;
    }

    static Map<Role, String> materials(Design d, Site site) {
        var palette = new EnumMap<Role, String>(Role.class);
        for (Role role : d.section().structure().roles())
            palette.put(role, site.verifyMaterial(d.section().materials().get(role)));
        return palette;
    }

    static String algorithm(Section s) {
        return switch (s.structure()) {
            case BEAM_SLAB -> "slab-1.1";
            case BEAM_BOX -> "box-1.2a/" + s.box();
            case BEAM_TWIN_GIRDER -> "twin-1.2a/" + s.twin();
        };
    }

    static boolean cardinal(Alignment a) {
        return a == null || a.x1() == a.x2() || a.z1() == a.z2();
    }

    static Layout prepare(Design d) {
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        Section s = d.section();
        if (s.spanCount() != 1) throw new IllegalArgumentException("single");
        if (d.elevation() != Math.rint(d.elevation()) || s.thickness() != Math.rint(s.thickness())
            || s.width() != Math.rint(s.width())) throw new IllegalArgumentException("integer");
        if (Math.abs(d.elevation()) > 30_000_000) throw new IllegalArgumentException("bounds");
        double area = a.length() * s.width();
        if (area > MAX_COLUMNS || area * s.thickness() > MAX_WRITES || a.length() > MAX_ROWS)
            throw new IllegalArgumentException("budget");

        // Two unit cells sharing a face span at most |nx|+|nz|+max(|nx|,|nz|) across u.
        // Require more clearance than that for an oblique pair of supercover strips.
        if (!cardinal(a)) {
            double x = Math.abs(a.x2() - a.x1()) / a.length();
            double z = Math.abs(a.z2() - a.z1()) / a.length();
            double limit = x + z + Math.max(x, z);
            if (s.twin() != null && s.twin().spacing() - s.twin().flange() <= limit
                    || s.box() != null && s.box().hollow() && s.box().width() - 2 * s.box().wall() <= limit)
                throw new IllegalArgumentException("separation");
        }
        Point[] deck = outline(d);
        var sweeps = new ArrayList<Sweep>();
        int[] total = {0};
        for (Band band : bands(s, cardinal(a))) {
            Point[] polygon = band.role() == Role.MAIN_GIRDER
                ? strip(deck, s.width(), band.start(), band.start() + band.width()) : deck;
            int top = (int) (d.elevation() - band.depth());
            int height = (int) band.height();
            int[] columns = {0};
            scan(polygon, (row, start, end) -> {
                columns[0] += end - start;
                if (columns[0] > MAX_COLUMNS || total[0] + (long) columns[0] * height > MAX_WRITES)
                    throw new IllegalArgumentException("budget");
            });
            if (columns[0] == 0) throw new IllegalArgumentException("path_required");
            total[0] += columns[0] * height;
            sweeps.add(new Sweep(polygon, top - height, top, band.role()));
        }
        return new Layout(d, sweeps, total[0]);
    }

    record Layout(Design design, List<Sweep> sweeps, int size) {
        BridgePlacementPlan finish(Key key, UUID job, Site site) {
            if (!key.bridge().equals(design.id()) || key.revision() != design.revision())
                throw new IllegalArgumentException("expired");
            var palette = materials(design, site);
            for (Sweep sweep : sweeps) scan(sweep.polygon(), (z, start, end) -> {
                for (int x = start; x < end; x++) site.checkColumn(x, z, sweep.bottom(), sweep.top());
            });
            var writes = new ArrayList<Write>(size);
            for (Sweep sweep : sweeps) scan(sweep.polygon(), (z, start, end) -> {
                for (int x = start; x < end; x++)
                    for (int y = sweep.bottom(); y < sweep.top(); y++)
                        writes.add(new Write(x, y, z, palette.get(sweep.role())));
            });
            return new BridgePlacementPlan(key, job, writes, List.of(), MaterialStatus.VERIFIED);
        }
    }

    public static BridgePlacementPlan plan(Design d, Key key, UUID job, Site site) {
        return prepare(d).finish(key, job, site);
    }
}
