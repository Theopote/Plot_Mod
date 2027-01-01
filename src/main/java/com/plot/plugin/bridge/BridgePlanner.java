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

    /** All interfaces are integer Y boundaries. The cap and standard abutment end just below bearingY. */
    record BeamLevels(int walkY, int deckUnderside, int bearingY) {
        static BeamLevels of(Design design) {
            var s = design.section();
            double underside = design.elevation() - s.thickness();
            return new BeamLevels((int) design.elevation(), (int) underside, (int) (underside - s.girderHeight()));
        }
    }

    record Band(double start, double width, double depth, double height, Role role) {}
    record Span(int z, int start, int end) {}
    record Sweep(List<Span> rows, int bottom, int top, Role role) {}

    /** Deck/girder XZ columns from a prepared layout (approach ownership). */
    static Set<BridgeSupports.Cell> deckCells(Layout layout) {
        var cells = new LinkedHashSet<BridgeSupports.Cell>();
        for (var sweep : layout.sweeps()) {
            if (sweep.role() != Role.DECK_SURFACE && sweep.role() != Role.DECK_BODY
                && sweep.role() != Role.MAIN_GIRDER) continue;
            for (var row : sweep.rows())
                for (int x = row.start(); x < row.end(); x++)
                    cells.add(new BridgeSupports.Cell(x, row.z()));
        }
        return cells;
    }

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

    static boolean isDetailRole(Role role) {
        return role == Role.STAY || role == Role.MAIN_CABLE || role == Role.HANGER
            || role == Role.COVER_POST || role == Role.ROOF;
    }

    static String orientPillarState(String state, Role role, Alignment a) {
        if (state == null || a == null || !cardinal(a) || !state.contains("axis=y")) return state;
        boolean horizontalMember = role == Role.DECK_SURFACE || role == Role.DECK_BODY
            || role == Role.MAIN_GIRDER || role == Role.TRUSS_CHORD || role == Role.ROOF;
        if (!horizontalMember) return state;
        if (a.z1() == a.z2()) return state.replace("axis=y", "axis=x");
        if (a.x1() == a.x2()) return state.replace("axis=y", "axis=z");
        return state;
    }

    static Map<Role, String> materials(Design d, Site site) {
        var palette = new EnumMap<Role, String>(Role.class);
        for (Role role : d.section().structure().roles()) {
            String raw = d.section().materials().get(role);
            String verified = isDetailRole(role) ? site.verifyDetailMaterial(raw)
                : role == Role.DECK_SURFACE ? site.verifyDeckMaterial(raw) : site.verifyMaterial(raw);
            palette.put(role, verified);
        }
        if (BridgeSupports.active(d)) {
            var spec = d.section().support();
            palette.put(Role.PIER_CAP,site.verifyMaterial(spec.capMaterial()));
            palette.put(Role.PIER,site.verifyMaterial(spec.pierMaterial()));
        }
        if (BridgeAbutments.active(d))
            palette.put(Role.ABUTMENT_BODY, site.verifyMaterial(d.section().abutment().material()));
        if (BridgeApproach.active(d)) {
            ApproachSpec ap = d.section().approach();
            String surface = ap.surfaceMaterial() == null || ap.surfaceMaterial().isBlank()
                ? d.section().materials().get(Role.DECK_SURFACE) : ap.surfaceMaterial();
            String fill = ap.fillMaterial() == null || ap.fillMaterial().isBlank()
                ? "minecraft:stone_bricks" : ap.fillMaterial();
            palette.put(Role.APPROACH_SURFACE, site.verifyDeckMaterial(surface));
            palette.put(Role.APPROACH_FILL, site.verifyMaterial(fill));
        }
        if (d.section().cover() != null) {
            palette.put(Role.COVER_POST, site.verifyDetailMaterial(d.section().cover().post()));
            palette.put(Role.ROOF, site.verifyDetailMaterial(d.section().cover().roof()));
        }
        return palette;
    }

    static String algorithm(Section s) {
        String base = switch (s.structure()) {
            case TRESTLE -> "trestle-v1/" + s.trestle();
            case SUSPENSION -> "suspension-v1/" + s.stay();
            case STAYED -> "stay-v1/" + s.stay();
            case TRUSS -> "truss-v1/" + s.truss();
            case FRAME -> "frame-v1/" + s.frame();
            case ARCH -> "arch-v1/" + s.arch();
            case BEAM_SLAB -> "slab-1.2a-grid2";
            case BEAM_BOX -> "box-1.2a-grid2/" + s.box();
            case BEAM_TWIN_GIRDER -> "twin-1.2a-grid2/" + s.twin();
        };
        if (s.approach() != null && s.approach().enabled())
            base += "/approach-1.3a32a/" + s.approach().placement() + "/" + s.approach().length()
                + (s.approach().shouldPave() ? "/pave" : "/nopave");
        if (s.approach() != null && s.approach().enabled() && s.approach().allowsExcavationAnalysis())
            base += "/cut-v3";
        if (s.crossSection() != null) base += "/cross-v1/" + s.crossSection();
        if (s.cover() != null) base += "/cover-v1/" + s.cover();
        if (s.decor() != null && !s.decor().isEmpty()) base += "/decor-v1/" + s.decor();
        return base + "/roles-v1";
    }

    static boolean cardinal(Alignment a) {
        return a == null || a.shape() == null && (a.x1() == a.x2() || a.z1() == a.z2());
    }

    static Layout prepare(Design d) {
        Alignment a = d.alignment();
        if (a == null) throw new IllegalArgumentException("path_required");
        Section s = d.section();
        if (s.support() == null && (s.spanCount() != 1 || BridgeSpans.count(d) != 1)) throw new IllegalArgumentException("single");
        if (d.elevation() != Math.rint(d.elevation()) || s.thickness() != Math.rint(s.thickness())
            || s.width() != Math.rint(s.width())) throw new IllegalArgumentException("integer");
        if (Math.abs(d.elevation()) > 30_000_000) throw new IllegalArgumentException("bounds");
        double length = BridgePath.constructionLength(a, s.width());
        double area = length * s.width();
        if (area > MAX_COLUMNS || area * s.thickness() > MAX_WRITES || length > MAX_ROWS)
            throw new IllegalArgumentException("budget");

        if (s.cover() != null) s.cover().validate(d);
        if (s.structure().straightLevelOnly() && d.profile() != null)
            throw new IllegalArgumentException("member_alignment");
        if (d.profile() != null) d.profile().validate((int) d.elevation(), length);
        if (a.shape() != null) return BridgeCurvedLayout.prepare(d);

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
        int total = 0;
        record Strip(double start, double width) {}
        var scanned = new HashMap<Strip, List<Span>>();
        var footprint = new HashMap<Integer, Span>();
        for (Band band : bands(s, cardinal(a))) {
            // Deck layers and matching flanges reuse the same validated row intervals.
            var stripKey = new Strip(band.start(), band.width());
            var rows = scanned.computeIfAbsent(stripKey, ignored -> {
                Point[] polygon = band.role() == Role.MAIN_GIRDER
                    ? strip(deck, s.width(), band.start(), band.start() + band.width()) : deck;
                var result = new ArrayList<Span>();
                scan(a, s.width(), band, polygon, (row, start, end) -> {
                    var span = new Span(row, start, end);
                    if (band.role() == Role.DECK_SURFACE) footprint.put(row, span);
                    Span deckRow = footprint.get(row);
                    if (deckRow == null || start < deckRow.start || end > deckRow.end)
                        throw new IllegalArgumentException("bounds");
                    result.add(span);
                });
                if (result.isEmpty()) throw new IllegalArgumentException("path_required");
                return List.copyOf(result);
            });
            int top = (int) (d.elevation() - band.depth());
            int height = (int) band.height();
            int columns = rows.stream().mapToInt(row -> row.end - row.start).sum();
            if (columns > MAX_COLUMNS || total + (long) columns * height > MAX_WRITES)
                throw new IllegalArgumentException("budget");
            total += columns * height;
            sweeps.add(new Sweep(rows, top - height, top, band.role()));
        }
        return assemble(d, sweeps, total);
    }

    static Layout assemble(Design d, List<Sweep> sweeps, int total) {
        if (d.section().trestle() != null) return d.section().trestle().build(d, sweeps, total);
        if (d.section().truss() != null) return BridgeTrussPlanner.prepare(d, sweeps, total);
        if (d.section().frame() != null) return BridgeFramePlanner.prepare(d, sweeps, total);
        if (d.section().arch() != null) return BridgeArchPlanner.prepare(d, sweeps, total);
        if (d.profile() != null) return BridgeGradeLayout.prepare(d, sweeps, total);
        int bearingTop = BeamLevels.of(d).bearingY();
        var bearings = new ArrayList<Set<BridgeSupports.Cell>>();
        for (var sweep : sweeps) if (sweep.bottom == bearingTop) {
            var bearing = new HashSet<BridgeSupports.Cell>();
            for (var row : sweep.rows) for (int x = row.start; x < row.end; x++)
                bearing.add(new BridgeSupports.Cell(x, row.z));
            bearings.add(bearing);
        }
        BridgeSupports.Layout supports = null;
        if (BridgeSupports.active(d)) {
            supports = BridgeSupports.prepare(d, total, bearings);
        }
        // Geometry-only abutment checks before any terrain reads (overlap / contact / pier exclusive).
        BridgeAbutments.Footprint abutments = null;
        if (BridgeAbutments.active(d)) {
            Set<BridgeSupports.Cell> pierCells = new HashSet<>();
            if (supports != null) for (var station : supports.stations()) {
                pierCells.addAll(station.cap());
                pierCells.addAll(station.feet());
            }
            abutments = BridgeAbutments.prepare(d, pierCells, bearings);
        }
        var layout = new Layout(d, List.copyOf(sweeps), total, supports, abutments);
        return d.section().stay() == null ? layout : d.section().stay().build(layout);

    }

    record Layout(Design design, List<Sweep> sweeps, int size, BridgeSupports.Layout supports,
                  BridgeAbutments.Footprint abutments) {
        Layout(Design design, List<Sweep> sweeps, int size, BridgeSupports.Layout supports) {
            this(design, sweeps, size, supports, null);
        }

        BridgePlacementPlan finish(Key key, UUID job, Site site) {
            return finish(key, job, site, false);
        }

        BridgePlacementPlan finish(Key key, UUID job, Site site, boolean freeBuild) {
            if (!key.bridge().equals(design.id()) || key.revision() != design.revision())
                throw new IllegalArgumentException("expired");
            var palette = materials(design, site);
            var cross = design.section().crossSection();
            var partition = cross == null ? null : new BridgeCrossSection.Partition(design);
            var surfaces = cross == null ? List.<String>of() : cross.bands().stream()
                .map(band -> site.verifyDeckMaterial(band.material())).toList();
            var writes = new ArrayList<Write>(size);
            var roles = new HashMap<Write, Role>();
            var warnings = new ArrayList<String>();
            int bearingTop = design.profile() == null ? BeamLevels.of(design).bearingY() : Integer.MIN_VALUE;
            for (Sweep sweep : sweeps) for (Span span : sweep.rows()) {
                for (int x = span.start; x < span.end; x++) {
                    site.checkColumn(x, span.z, sweep.bottom(), sweep.top());
                    for (int y = sweep.bottom(); y < sweep.top(); y++) {
                        String state = partition != null && sweep.role() == Role.DECK_SURFACE
                            ? surfaces.get(partition.index(x, span.z)) : palette.get(sweep.role());
                        state = orientPillarState(state, sweep.role(), design.alignment());
                        var write = new Write(x, y, span.z, state);
                        writes.add(write);
                        roles.put(write, sweep.role());
                    }
                }
            }
            var budget = new ProbeBudget();
            try {
                BridgeTrussPlanner.checkPassage(design, sweeps, site, budget);
                BridgeArchPlanner.checkPassage(design, sweeps, site, budget);
            } catch (RuntimeException e) {
                if (!freeBuild || isHardFailure(e)) throw e;
                addWarning(warnings, "warn_free_build_clearance_ignored");
            }
            if (design.section().cover() != null)
                design.section().cover().append(design, site, writes, roles, palette, budget);
            BridgeRailings.append(design, partition, site, writes, roles, budget);
            BridgeSupports.Snapshot snapshot = null;
            Set<BridgeSupports.Cell> pierCells = new HashSet<>();
            if (supports != null) {
                if (!(site instanceof BridgeSupports.Land land)) {
                    if (!freeBuild) throw new IllegalArgumentException("no_ground");
                    addWarning(warnings, "warn_free_build_piers_skipped");
                } else {
                    snapshot = BridgeSupports.append(supports, land, palette, writes,
                        BridgeSupports.allowWater(design), budget, freeBuild, warnings);
                    for (var station : snapshot.layout().stations()) {
                        pierCells.addAll(station.cap());
                        pierCells.addAll(station.feet());
                    }
                }
            }
            if (abutments != null && (!abutments.start().isEmpty() || !abutments.end().isEmpty())) {
                if (!(site instanceof BridgeSupports.Land land)) {
                    if (!freeBuild) throw new IllegalArgumentException("no_ground");
                    addWarning(warnings, "warn_free_build_abutments_skipped");
                } else {
                    var abut = BridgeAbutments.append(design, abutments, land, palette, writes, pierCells,
                        budget, freeBuild, warnings);
                    if (!abut.isEmpty()) {
                        if (snapshot == null) {
                            var emptyLayout = new BridgeSupports.Layout(bearingTop, bearingTop, List.of());
                            snapshot = new BridgeSupports.Snapshot(emptyLayout, Map.of(), Map.of(), "", "", false,
                                abut.digest(), 0, 0, 0, 0, abut);
                        } else {
                            snapshot = snapshot.withAbutments(abut);
                        }
                    }
                }
            }
            if (BridgeApproach.active(design)) {
                if (!(site instanceof BridgeSupports.Land land)) {
                    if (!freeBuild) throw new IllegalArgumentException("no_ground");
                    addWarning(warnings, "warn_free_build_approach_skipped");
                } else {
                    int mark = writes.size();
                    try {
                        var approach = BridgeApproachPlanner.append(design, this, land, palette, writes, pierCells, budget);
                        if (snapshot == null) {
                            var emptyLayout = new BridgeSupports.Layout(bearingTop, bearingTop, List.of());
                            snapshot = new BridgeSupports.Snapshot(emptyLayout, Map.of(), Map.of(), "", "", false,
                                approach.digest(), 0, 0, 0, 0, BridgeAbutments.Terrain.none(), approach);
                        } else {
                            snapshot = snapshot.withApproach(approach);
                        }
                    } catch (RuntimeException e) {
                        if (!freeBuild || isHardFailure(e)) throw e;
                        writes.subList(mark, writes.size()).clear();
                        addWarning(warnings, "warn_free_build_approach_skipped");
                    }
                }
            }
            if (snapshot != null) key = snapshot.bind(key);
            for (Write w : writes) {
                if (roles.containsKey(w)) continue;
                var ap = snapshot == null ? null : snapshot.approach();
                var cell = new BridgeSupports.Cell(w.x(), w.z());
                Role role;
                if (ap != null && ap.isCut(w)) role = Role.APPROACH_CUT;
                else if (ap != null && ap.isFill(w)) role = Role.APPROACH_FILL;
                else if (ap != null && ap.isSurface(w)) role = Role.APPROACH_SURFACE;
                else if (snapshot != null && snapshot.abutments() != null && snapshot.abutments().containsBody(cell, w.y()))
                    role = Role.ABUTMENT_BODY;
                else if (snapshot != null && snapshot.pierLayer(w) > 0) role = Role.PIER;
                else if (snapshot != null && snapshot.stationForCap(cell) != null) role = Role.PIER_CAP;
                else throw new IllegalArgumentException("role_coverage");
                roles.put(w, role);
            }
            if (snapshot != null && site instanceof BridgeSupports.Land land) {
                BridgeSupports.appendYBranches(design, snapshot, land, palette, writes, roles, budget);
            }
            BridgeDecor.append(design, site, palette, writes, roles, budget);
            if (design.spans() != null) design.spans().checkVolumes(writes);
            return new BridgePlacementPlan(key, job, writes,
                List.of(),
                MaterialStatus.VERIFIED, snapshot, roles, design.source() != null, warnings);
        }
    }

    static boolean isHardFailure(RuntimeException e) {
        String code = e == null ? null : e.getMessage();
        return "chunk".equals(code)
            || "bounds".equals(code)
            || "permission".equals(code)
            || "busy".equals(code)
            || "protected".equals(code)
            || "budget".equals(code)
            || "expired".equals(code)
            || "world".equals(code)
            || "projection".equals(code);
    }

    static void addWarning(List<String> warnings, String key) {
        if (warnings != null && key != null && !warnings.contains(key)) {
            warnings.add(key);
        }
    }

    public static BridgePlacementPlan plan(Design d, Key key, UUID job, Site site) {
        return prepare(d).finish(key, job, site, false);
    }

    public static BridgePlacementPlan plan(Design d, Key key, UUID job, Site site, boolean freeBuild) {
        return prepare(d).finish(key, job, site, freeBuild);
    }
}
