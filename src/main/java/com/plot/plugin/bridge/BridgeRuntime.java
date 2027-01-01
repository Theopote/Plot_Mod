package com.plot.plugin.bridge;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.core.context.PluginContext;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.canvas.CanvasCamera;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import net.minecraft.util.math.BlockPos;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Synchronous bounded preview. Only the host placement queue performs writes. */
final class BridgeRuntime {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Plot/BridgeRuntime");
    private final PluginContext ctx;
    private final BridgeSession session;
    private final BridgeSite site;
    private final BridgePreview preview;
    private BridgeBuild build;
    private boolean confirming;
    private boolean freeBuild = true;
    private String issue;
    private int girders;
    private BridgeSupports.Cell problem;
    private String problemDetail;
    private BridgeApproachAnalysis.Result approachAnalysis;
    private Map<BridgeSupports.Cell, BridgeApproachExcavation.Verdict> cachedExcavByCell = Map.of();
    private BridgeApproachAnalysis.Result cachedExcavSource;
    private BridgeApproach.Footprint approachGeometry;
    private Design approachGeometryKey;
    private Alignment cachedOverlayAlignment;
    private Section cachedOverlaySection;
    private BridgePath cachedOverlayPath;
    private List<Double> cachedOverlayOffsets;
    private Alignment cachedProfileGroundAlignment;
    private double cachedProfileGroundWidth;
    private double[] cachedProfileGroundValues;
    private double[] cachedProfileWaterValues;
    private String cachedProfileWorld;
    BridgeSupports.Cell problem() { return problem; }
    String problemDetail() { return problemDetail; }
    boolean freeBuild() { return freeBuild; }
    void setFreeBuild(boolean value) {
        if (this.freeBuild != value) {
            this.freeBuild = value;
            invalidate();
        }
    }
    List<String> warnings() {
        var plan = preview == null ? null : preview.current();
        return plan == null ? List.of() : plan.warnings();
    }
    BridgeSupports.Snapshot terrain() {
        return preview == null || preview.current() == null ? null : preview.current().terrain();
    }
    BridgeApproachAnalysis.Result approachAnalysis() { return approachAnalysis; }
    BridgeApproach.Footprint approachGeometry(Design d) {
        if (d == null || !BridgeApproach.active(d)) {
            approachGeometry = null;
            approachGeometryKey = null;
            return BridgeApproach.Footprint.empty();
        }
        if (approachGeometryKey != null && approachGeometryKey.section().equals(d.section())
            && Objects.equals(approachGeometryKey.alignment(), d.alignment())
            && approachGeometryKey.elevation() == d.elevation()
            && Objects.equals(approachGeometryKey.profile(), d.profile())) {
            return approachGeometry;
        }
        approachGeometry = BridgeApproach.prepare(d);
        approachGeometryKey = d;
        return approachGeometry;
    }

    static int countGirders(BridgePlacementPlan plan, Design design) {
        return plan.count(BridgeProject.Role.MAIN_GIRDER);
    }

    record RoadReview(java.util.UUID token, BridgeProject project, com.plot.api.world.RoadSectionView snapshot,
                      BridgeRoadImport.Comparison comparison, BridgeRoadSeams.Report seams,
                      BridgeOwnership.BoundReview binding, BridgeRoadCandidates.Survey survey,
                      BridgePlacementPlan plan, long generation) {
        BridgeOwnership.Review ownership() { return binding.summary(); }
        boolean sameInputs(RoadReview next) {
            return next != null && generation == next.generation && matches(next.token, next.project, next.snapshot) && plan == next.plan
                && binding.equals(next.binding) && comparison.equals(next.comparison) && seams.equals(next.seams);
        }
        boolean matches(java.util.UUID job, BridgeProject current, com.plot.api.world.RoadSectionView live) {
            // A recapture can have identical geometry and different placement records.
            return token.equals(job) && project == current && live != null && snapshot == live;
        }
    }

    boolean current(RoadReview review) {
        return review != null && preview != null && preview.current() != null
            && ctx.commands().generation() == review.generation()
            && preview.current() == review.plan() && site.sameWorld(review.plan().key())
            && review.matches(preview.token(), session.project(), selectedRoad());
    }

    record RoadRecheck(RoadReview review, BridgeRoadCandidates.Recheck result, BridgeRoadAudit audit) {}

    RoadRecheck recheckRoad(Design d, RoadReview previous) {
        if (!current(previous)) throw new IllegalArgumentException("road_source");
        return BridgeRoadWindow.check(ctx.commands(), previous.generation(), () -> recheckReserved(d, previous));
    }

    private RoadRecheck recheckReserved(Design d, RoadReview previous) {
        site.ready();
        var fresh = compareRoad(d, false);
        if (!current(previous) || !previous.sameInputs(fresh))
            throw new IllegalArgumentException("road_source");
        var candidates = fresh.comparison().candidates().orElseThrow(() -> new IllegalArgumentException("road_source"));
        var result = candidates.recheck(site::clearanceOccupancy, () -> current(fresh));
        BridgeRoadAudit audit = null;
        if (!fresh.ownership().stale() && fresh.ownership().competing() == 0 && fresh.ownership().released() == 0
                && result.omittedClears().size() == candidates.protectedWrites().size()
                && candidates.duplicates().isEmpty() && candidates.unresolved().isEmpty()
                && candidates.heldOutside().isEmpty() && fresh.seams().missing() == 0
                && fresh.seams().steps() == 0 && fresh.seams().competingDesigns() == 0) {
            var full = d.source().planCells().orElseThrow(() -> new IllegalArgumentException("road_source"));
            if (!current(fresh)) throw new IllegalArgumentException("road_source");
            audit = BridgeRoadAudit.verify(fresh.plan(), full, fresh.comparison().partition().orElseThrow(),
                candidates, result);
        }
        // Ownership may change without replacing the project, road snapshot or preview.
        site.ready();
        if (!fresh.sameInputs(compareRoad(d, false))) throw new IllegalArgumentException("road_source");
        return new RoadRecheck(new RoadReview(fresh.token(), fresh.project(), fresh.snapshot(),
            fresh.comparison(), fresh.seams(), fresh.binding(), result.observed(), fresh.plan(), fresh.generation()), result, audit);
    }

    RoadReview compareRoad(Design d) {
        return compareRoad(d, true);
    }

    private RoadReview compareRoad(Design d, boolean surveyWorld) {
        long generation = ctx.commands().generation();
        var snapshot = selectedRoad();
        var project = session.project();
        if (snapshot == null || preview == null || preview.current() == null)
            throw new IllegalArgumentException("road_source");
        var key = site.key(session, d);
        var bound = terrain() == null ? key : terrain().bind(key);
        var plan = preview.require(bound);
        BridgeOwnership.BoundReview ownership;
        try {
            ownership = session.ownership(snapshot).bindReview(d);
        } catch (java.io.IOException invalid) {
            throw new IllegalArgumentException("road_ownership_invalid", invalid);
        }
        var comparison = BridgeRoadImport.compare(d, plan);
        if (!site.sameWorld(key)) throw new IllegalArgumentException("road_source");
        var survey = surveyWorld ? comparison.candidates().map(pair -> pair.survey(site::clearanceOccupancy)).orElse(null) : null;
        var review = new RoadReview(plan.job(), project, snapshot, comparison,
            BridgeRoadSeams.inspect(project, d, plan), ownership, survey, plan, generation);
        if (!current(review)) throw new IllegalArgumentException("road_source");
        return review;
    }
    int roleCount(BridgeProject.Role role) {
        return preview == null || preview.current() == null ? 0 : preview.current().count(role);
    }

    int girderCount() { return count() == 0 ? 0 : girders; }

    BridgeRuntime(PluginContext context, BridgeSession session) {
        ctx = context;
        this.session = session;
        site = new BridgeSite(ctx);
        preview = ctx.hasWorldServices() ? new BridgePreview(ctx.ghosts()) : null;
    }

    void invalidate() {
        if (preview != null) preview.clear();
        confirming = false;
        clearApproachAnalysis();
        clearApproachGeometry();
    }

    void clearApproachAnalysis() {
        approachAnalysis = null;
        cachedExcavByCell = Map.of();
        cachedExcavSource = null;
    }

    void clearApproachGeometry() {
        approachGeometry = null;
        approachGeometryKey = null;
        cachedOverlayAlignment = null;
        cachedOverlaySection = null;
        cachedOverlayPath = null;
        cachedOverlayOffsets = null;
        clearProfileGround();
    }

    private void clearProfileGround() {
        cachedProfileGroundAlignment = null;
        cachedProfileGroundValues = null;
        cachedProfileWaterValues = null;
        cachedProfileWorld = null;
    }

    static boolean profileCacheMatches(String cachedWorld, String currentWorld) {
        return cachedWorld != null && cachedWorld.equals(currentWorld);
    }

    private String profileWorld() {
        return ctx.hasWorldServices() && sameProject() ? approachWorldKeyOrNull() : null;
    }

    double[] cachedProfileGround(Design d) {
        if (d == null || d.alignment() == null || cachedProfileGroundValues == null) return null;
        if (!profileCacheMatches(cachedProfileWorld, profileWorld())) {
            clearProfileGround();
            return null;
        }
        if (Objects.equals(cachedProfileGroundAlignment, d.alignment())
            && cachedProfileGroundWidth == d.section().width()) {
            return cachedProfileGroundValues;
        }
        return null;
    }

    double[] cachedProfileWater(Design d) {
        if (cachedProfileGround(d) == null) return null;
        return cachedProfileWaterValues;
    }

    double[] sampleProfileWater(Design d) {
        if (cachedProfileGround(d) == null) sampleProfileGround(d);
        return cachedProfileWater(d);
    }

    double[] sampleProfileGround(Design d) {
        clearProfileGround();
        if (d == null || d.alignment() == null) return null;
        String world = profileWorld();
        if (world == null) return null;
        try {
            var path = BridgePath.construction(d.alignment(), d.section().width());
            double[][] sampled = profileTerrainAndWater(path);
            if (!world.equals(profileWorld())) return null;
            cachedProfileWorld = world;
            cachedProfileGroundAlignment = d.alignment();
            cachedProfileGroundWidth = d.section().width();
            cachedProfileGroundValues = sampled[0];
            cachedProfileWaterValues = sampled[1];
            return sampled[0];
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Valid identity or null — never projection-only success. */
    String approachWorldKeyOrNull() {
        try {
            String key = site.approachWorldIdentity();
            return key == null || key.isBlank() ? null : key;
        } catch (RuntimeException e) {
            return null;
        }
    }

    String approachWorldKey() {
        String key = approachWorldKeyOrNull();
        return key == null ? "" : key;
    }

    /**
     * Explicit Generate read. Any BridgePlanner.prepare failure → geometry_unavailable
     * immediately (no terrain sampling, no empty-deck degrade).
     */
    BridgeApproachAnalysis.Result analyzeApproach(Design d) {
        approachAnalysis = null;
        if (d == null || !BridgeApproach.active(d)) return null;
        String worldKey = approachWorldKeyOrNull();
        if (worldKey == null) {
            approachAnalysis = BridgeApproachAnalysis.emptyIssue(d, "invalid", "world");
            return approachAnalysis;
        }
        BridgeApproachAnalysis.WorldBounds bounds;
        try {
            bounds = site.worldBounds();
        } catch (RuntimeException e) {
            approachAnalysis = BridgeApproachAnalysis.emptyIssue(d, "invalid", "world");
            return approachAnalysis;
        }
        BridgeAbutments.Footprint abutFoot;
        Set<BridgeSupports.Cell> deck;
        try {
            var layout = BridgePlanner.prepare(d);
            abutFoot = layout.abutments();
            deck = BridgePlanner.deckCells(layout);
        } catch (RuntimeException e) {
            approachAnalysis = BridgeApproachAnalysis.emptyIssue(d, worldKey, "geometry_unavailable");
            return approachAnalysis;
        }
        approachAnalysis = BridgeApproachAnalysis.analyze(d, site, worldKey, abutFoot, bounds, deck);
        return approachAnalysis;
    }

    boolean approachAnalysisCurrent(Design d) {
        return BridgeApproachAnalysis.matches(approachAnalysis, d, approachWorldKey());
    }

    void dispose() {
        invalidate();
        BridgeBuild active = task();
        if (active != null && active.running()) active.detach();
    }

    boolean designEditsAllowed() {
        return ctx.commands().editsAllowed() && (build == null || !build.running());
    }

    void reset() {
        invalidate();
        issue = null;
        problem = null;
        problemDetail = null;
        if (build != null && !build.running()) build = null;
    }

    record AutoElevation(int elevation, BridgeProfile profile) {}

    /**
     * Samples terrain and water along the current path and computes a safe deck elevation
     * (plus a smooth grade profile when the two banks differ and the structure supports grades).
     */
    AutoElevation autoFitElevation(Design d) {
        if (d == null || d.alignment() == null) throw new IllegalArgumentException("path_required");
        var path = BridgePath.construction(d.alignment(), d.section().width());
        String world = profileWorld();
        double[][] tw = profileTerrainAndWater(path);
        double[] ground = tw[0];
        double[] water = tw[1];
        if (profileCacheMatches(world, profileWorld())) {
            cachedProfileWorld = world;
            cachedProfileGroundAlignment = d.alignment();
            cachedProfileGroundWidth = d.section().width();
            cachedProfileGroundValues = ground;
            cachedProfileWaterValues = water;
        } else {
            clearProfileGround();
        }
        return computeAutoElevation(d, ground, water);
    }

    static AutoElevation computeAutoElevation(Design d, double[] ground, double[] water) {
        int fallback = (int) Math.round(d.elevation());
        int[] ends = BridgeProfileEditor.fitTerrainEnds(ground, fallback, fallback);
        int startY = ends[0], endY = ends[1];
        double maxWater = Double.NEGATIVE_INFINITY;
        if (water != null) {
            for (double w : water) if (Double.isFinite(w)) maxWater = Math.max(maxWater, w);
        }
        int clearanceAboveWater = Double.isFinite(maxWater)
            ? (int) Math.ceil(maxWater) + (int) Math.ceil(d.section().thickness() + d.section().girderHeight()) + 2
            : Integer.MIN_VALUE;
        if (d.section().structure().straightLevelOnly() || Math.abs(endY - startY) <= 1) {
            int level = Math.max(Math.max(startY, endY), clearanceAboveWater);
            return new AutoElevation(level, null);
        }
        List<BridgeProfile.Control> controls = List.of();
        if (clearanceAboveWater > Math.max(startY, endY)) {
            controls = List.of(new BridgeProfile.Control(BridgeProfile.SCALE / 2, clearanceAboveWater));
        }
        return new AutoElevation(startY, new BridgeProfile(endY, controls));
    }

    /** A bounded, read-only graph sample returning [groundWalkYs, waterSurfaceYs]. */
    double[][] profileTerrainAndWater(BridgePath path) {
        int n = Math.min(128, Math.max(1, (int) Math.ceil(path.length())));
        double[] ground = new double[n + 1];
        double[] water = new double[n + 1];
        java.util.Arrays.fill(ground, Double.NaN);
        java.util.Arrays.fill(water, Double.NaN);
        if (!ctx.hasWorldServices() || !sameProject()) return new double[][]{ground, water};
        for (int i = 0; i <= n; i++) {
            var p = path.at(path.length() * ((double) i / n)).point();
            var cell = new BridgeSupports.Cell((int) Math.floor(p.x()), (int) Math.floor(p.z()));
            try {
                int[] tw = site.columnTerrainAndWaterY(cell);
                ground[i] = tw[0];
                if (tw[1] != Integer.MIN_VALUE) water[i] = tw[1];
            } catch (IllegalArgumentException unavailable) {
                // No synthetic elevation for missing terrain.
            }
        }
        return new double[][]{ground, water};
    }

    /** A bounded, read-only graph sample. Unknown chunks leave a gap in the graph. */
    double[] profileGround(BridgePath path) {
        return profileTerrainAndWater(path)[0];
    }

    com.plot.api.world.RoadSectionView selectedRoad() {
        if (session.temporary() || !ctx.hasWorldServices() || !sameProject()) return null;
        try {
            var source = com.plot.api.world.RoadSectionView.selected();
            if (source == null || !session.matches(source.project(), source.file())
                    || !source.world().equals(ctx.clientWorld().worldSessionKey())
                    || !source.dimension().equals(site.world().getRegistryKey().getValue().toString())
                    || !source.projection().equals(site.projection().toString())) return null;
            return source;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
    private boolean sameProject() {
        var project = ctx.appState().getCurrentProject();
        return project != null && session.matches(project.getId(), project.getFilePath());
    }

    void tick(Design d) {
        if (cachedProfileGroundValues != null && !profileCacheMatches(cachedProfileWorld, profileWorld())) clearProfileGround();
        // Approach analysis must expire even without a formal Ghost.
        if (approachAnalysis != null) {
            if (d == null || !sameProject() || !approachAnalysisCurrent(d)) {
                clearApproachAnalysis();
            }
        }
        if (preview == null || preview.current() == null) return;
        try {
            var key = preview.current().key();
            if (d == null || !sameProject() || !site.sameWorld(key)
                    || !key.bridge().equals(d.id()) || key.revision() != d.revision()
                    || !key.projection().equals(site.projection().toString())) throw new IllegalArgumentException();
        } catch (RuntimeException expired) {
            if (preview != null) preview.clear();
            confirming = false;
            issue = "expired";
        }
    }

    Alignment pick() {
        var selection = ctx.appState().getSelectedShapes();
        if (selection.size() != 1) throw new IllegalArgumentException("pick_line");
        return toAlignment(selection.getFirst());
    }

    Alignment toAlignment(com.plot.core.model.Shape shape) {
        if (shape == null) throw new IllegalArgumentException("pick_line");
        try {
            site.projection();
            if (shape instanceof LineShape line) {
                Vec2d a = ctx.coordinates().canvasToMinecraftWorld(line.getStart());
                Vec2d b = ctx.coordinates().canvasToMinecraftWorld(line.getEnd());
                return new Alignment(Space.WORLD_XZ, a.x, a.y, b.x, b.y);
            }
            if (shape instanceof com.plot.core.geometry.shapes.PolylineShape poly) {
                var pts = poly.getPoints();
                if (pts == null || pts.size() < 2 || pts.size() > BridgePath.MAX_INTERIOR + 2)
                    throw new IllegalArgumentException("pick_line");
                List<BridgePath.Point> world = new java.util.ArrayList<>(pts.size());
                for (Vec2d pt : pts) {
                    Vec2d w = ctx.coordinates().canvasToMinecraftWorld(pt);
                    world.add(new BridgePath.Point(w.x, w.y));
                }
                var start = world.getFirst();
                var end = world.getLast();
                BridgePath.Shape curve = world.size() == 2 ? null
                    : new BridgePath.Shape(List.copyOf(world.subList(1, world.size() - 1)), 6.0);
                return new Alignment(Space.WORLD_XZ, start.x(), start.z(), end.x(), end.z(), curve);
            }
            throw new IllegalArgumentException("pick_line");
        } catch (IllegalArgumentException bad) {
            throw bad;
        } catch (RuntimeException unavailable) {
            throw new IllegalArgumentException("projection", unavailable);
        }
    }

    boolean canUndoWorldBuild() {
        if (!ctx.hasWorldServices() || ctx.commands() == null || !ctx.commands().canUndo()) return false;
        var top = ctx.commands().peekUndoCommand();
        return top instanceof BridgeBuild && build == null && !ctx.placement().isBusy() && ctx.commands().editsAllowed();
    }

    void undoLastWorldBuild() {
        if (canUndoWorldBuild()) {
            ctx.commands().undo();
        }
    }

    String worldReadinessWarning() {
        if (!ctx.hasWorldServices() || ctx.projection() == null) return null;
        var readiness = ctx.projection().checkWorldModificationReadiness();
        if (readiness == null || readiness.ready()) return null;
        return readiness.message();
    }

    void overlay(Design d, ImDrawList draw, CanvasCamera camera) {
        if (d == null || d.alignment() == null || !ctx.hasWorldServices() || !sameProject()) return;
        var projection = ctx.coordinates().captureProjection();
        if (projection == null || !projection.isValid()) return;
        java.util.function.BiConsumer<SlabPlanner.Point[], Integer> contour = (polygon, color) -> {
            var points = new Vec2d[4];
            for (int i = 0; i < 4; i++)
                points[i] = camera.worldToScreen(projection.toCanvas(new Vec2d(polygon[i].x(), polygon[i].z())));
            for (int i = 0; i < 4; i++) {
                Vec2d a = points[i], b = points[(i + 1) % 4];
                draw.addLine((float) a.x, (float) a.y, (float) b.x, (float) b.y, color, 2f);
            }
        };
        BridgePath curvedPath = null;
        if (d.alignment().shape() != null) {
            try {
                BridgePath path;
                List<Double> offsets;
                if (Objects.equals(cachedOverlayAlignment, d.alignment())
                    && Objects.equals(cachedOverlaySection, d.section())
                    && cachedOverlayPath != null && cachedOverlayOffsets != null) {
                    path = cachedOverlayPath;
                    offsets = cachedOverlayOffsets;
                } else {
                    path = BridgePath.construction(d.alignment(), d.section().width());
                    double half = d.section().width() / 2;
                    var offsetSet = new java.util.LinkedHashSet<Double>(java.util.List.of(0.0, half, -half));
                    for (var band : BridgePlanner.bands(d.section(), false)) {
                        if (band.role() != Role.MAIN_GIRDER || band.depth() != d.section().thickness()) continue;
                        offsetSet.add(half - band.start());
                        offsetSet.add(half - band.start() - band.width());
                    }
                    offsets = List.copyOf(offsetSet);
                    cachedOverlayAlignment = d.alignment();
                    cachedOverlaySection = d.section();
                    cachedOverlayPath = path;
                    cachedOverlayOffsets = offsets;
                }
                curvedPath = path;
                double half = d.section().width() / 2;
                for (double u : offsets) {
                    // Outer deck edges use selection accent (road SELECTED outline); centerline stays gold.
                    int color = u == 0
                        ? 0xffedd77b
                        : Math.abs(u) == half ? PluginUiColors.ACCENT_BLUE : 0xffd59e74;
                    float thickness = Math.abs(u) == half ? 2.5f : 2f;
                    Vec2d previous = null;
                    for (var frame : path.frames()) {
                        var point = frame.offset(u);
                        var screen = camera.worldToScreen(projection.toCanvas(new Vec2d(point.x(), point.z())));
                        if (previous != null) {
                            draw.addLine(
                                (float) previous.x, (float) previous.y,
                                (float) screen.x, (float) screen.y, color, thickness);
                        }
                        previous = screen;
                    }
                }
                if (BridgeSupports.active(d)) {
                    int n = BridgeSpans.count(d);
                    var spec = d.section().support();
                    if (n <= BridgeSupports.MAX_COLUMNS + 1) for (int i = 1; i < n; i++) {
                        var f = path.at(path.length() * BridgeSpans.ratio(d, i, n));
                        double dx = f.tx() * spec.capDepth(), dz = f.tz() * spec.capDepth();
                        contour.accept(SlabPlanner.orientedOutline(f.point().x() - dx / 2, f.point().z() - dz / 2,
                            dx, dz, spec.capWidth() / 2.0), 0xff74b9e6);
                        var p = camera.worldToScreen(projection.toCanvas(new Vec2d(f.point().x(), f.point().z())));
                        draw.addText((float) p.x + 4, (float) p.y + 4, 0xff74b9e6, "P" + i);
                    }
                }
            } catch (IllegalArgumentException invalid) {
                // The panel reports invalid geometry. Never show the straight chord as a fallback.
                return;
            }
        } else {
            var outline = SlabPlanner.outline(d);
            contour.accept(outline, PluginUiColors.ACCENT_BLUE);
            var section = d.section();
            for (var band : BridgePlanner.bands(section, BridgePlanner.cardinal(d.alignment()))) {
                if (band.role() == Role.MAIN_GIRDER && band.depth() == section.thickness())
                    contour.accept(SlabPlanner.strip(outline, section.width(), band.start(), band.start() + band.width()),
                        0xffd59e74);
            }
            if (BridgeSupports.active(d)) {
                int n = BridgeSpans.count(d);
                var spec = section.support();
                double x = (outline[0].x()+outline[3].x())/2, z = (outline[0].z()+outline[3].z())/2;
                double dx = outline[1].x()-outline[0].x(), dz = outline[1].z()-outline[0].z();
                double length = d.alignment().length();
                if (n <= BridgeSupports.MAX_COLUMNS+1) for (int i=1;i<n;i++) {
                    double ratio = BridgeSpans.ratio(d, i, n);
                    if (BridgeSpans.custom(d) && BridgeSpans.swapped(d)) ratio = 1 - ratio;
                    double cx = x + dx * ratio, cz = z + dz * ratio;
                    var cap = new SlabPlanner.Point[4];
                    for (int j=0;j<4;j++) {
                        double s = (j==0 || j==3 ? -.5 : .5)*spec.capDepth()/length;
                        double u = (j<2 ? .5 : -.5)*spec.capWidth()/length;
                        cap[j] = new SlabPlanner.Point(cx+dx*s-dz*u,cz+dz*s+dx*u);
                    }
                    contour.accept(cap,0xff74b9e6);
                    var p = camera.worldToScreen(projection.toCanvas(new Vec2d(cx,cz)));
                    draw.addCircleFilled((float)p.x,(float)p.y,4,0xff74b9e6);
                    draw.addText((float)p.x+4,(float)p.y+4,0xff74b9e6,"P"+i);
                }
            }
        }
        if (BridgeAbutments.active(d)) {
            var labeled = new HashSet<String>();
            for (var outlineAbut : BridgeAbutments.outlineRects(d)) {
                contour.accept(outlineAbut.polygon(), 0xff987653);
                if (!labeled.add(outlineAbut.label())) continue; // one label per end
                double cx = 0, cz = 0;
                for (var p : outlineAbut.polygon()) { cx += p.x(); cz += p.z(); }
                cx /= 4; cz /= 4;
                var screen = camera.worldToScreen(projection.toCanvas(new Vec2d(cx, cz)));
                draw.addCircleFilled((float) screen.x, (float) screen.y, 4, 0xff987653);
                draw.addText((float) screen.x + 4, (float) screen.y + 4, 0xff987653, outlineAbut.label());
            }
        }
        if (BridgeApproach.active(d)) {
            try {
                for (var outlineAp : approachGeometry(d).outlines())
                    contour.accept(outlineAp.polygon(), 0xff8a8a70); // blue-gray platform
            } catch (RuntimeException ignored) {
                // Incomplete approach params while editing.
            }
            if (approachAnalysisCurrent(d) && approachAnalysis != null && approachAnalysis.ok()) {
                if (cachedExcavSource != approachAnalysis) {
                    var excavMap = new HashMap<BridgeSupports.Cell, BridgeApproachExcavation.Verdict>();
                    if (approachAnalysis.excavation() != null)
                        for (var col : approachAnalysis.excavation().columns())
                            excavMap.put(col.cell(), col.verdict());
                    cachedExcavByCell = excavMap;
                    cachedExcavSource = approachAnalysis;
                }
                float viewW = imgui.ImGui.getIO().getDisplaySizeX();
                float viewH = imgui.ImGui.getIO().getDisplaySizeY();
                for (var diff : approachAnalysis.diffs()) {
                    // ImGui ABGR: fill blue / cut safety / conflict legend colors
                    int color;
                    if (diff.kind() == BridgeApproachAnalysis.CellClass.CUT
                        && cachedExcavByCell.containsKey(diff.cell())) {
                        color = switch (cachedExcavByCell.get(diff.cell())) {
                            case SAFE -> 0xff3e5a6b;
                            case OVER_DEPTH -> 0xff2a2a9a;
                            case UNSAFE -> 0xff2a4cff;
                            case STRUCTURE_CONFLICT -> 0xff4a2a8a;
                        };
                    } else {
                        color = switch (diff.kind()) {
                            case FILL -> 0xffff8c3a; // ABGR for #3A8CFF fill blue
                            case CUT -> 0xff3e5a6b;
                            case ABUT_CONFLICT -> 0xff2a2add;
                            case UNSAFE -> 0xff2222aa;
                            case OWNED_BY_DECK, OWNED_BY_ABUT -> 0xff556677;
                            case NONE -> 0;
                        };
                    }
                    if (color == 0) continue;
                    var p = camera.worldToScreen(projection.toCanvas(
                        new Vec2d(diff.cell().x() + 0.5, diff.cell().z() + 0.5)));
                    if (p.x < -16 || p.x > viewW + 16 || p.y < -16 || p.y > viewH + 16) continue;
                    draw.addRectFilled((float) p.x - 3, (float) p.y - 3, (float) p.x + 3, (float) p.y + 3, color);
                }
            }
        }
        Alignment line = d.alignment();
        Vec2d a = camera.worldToScreen(projection.toCanvas(new Vec2d(line.x1(), line.z1())));
        Vec2d b = camera.worldToScreen(projection.toCanvas(new Vec2d(line.x2(), line.z2())));
        if (curvedPath == null) {
            draw.addLine((float) a.x, (float) a.y, (float) b.x, (float) b.y, 0xffedd77b, 2f);
        }
        draw.addCircleFilled((float) a.x, (float) a.y, 4f, 0xff88f3ff);
        draw.addCircleFilled((float) b.x, (float) b.y, 4f, 0xffb9d594);
        Vec2d midScreen;
        if (curvedPath != null) {
            var midPt = curvedPath.at(curvedPath.length() * 0.5).point();
            midScreen = camera.worldToScreen(projection.toCanvas(new Vec2d(midPt.x(), midPt.z())));
        } else {
            midScreen = new Vec2d((a.x + b.x) / 2, (a.y + b.y) / 2);
        }
        draw.addText((float) (midScreen.x + 6), (float) (midScreen.y + 6),
            0xffffffff, String.format(Locale.ROOT, "W %.2f", d.section().width()));
    }

    void refresh(Design d) {
        issue = null;
        problem = null;
        problemDetail = null;
        confirming = false;
        try {
            if (preview == null || !sameProject()) throw new IllegalArgumentException("world");
            var token = preview.begin();
            var layout = BridgePlanner.prepare(d);
            site.ready();
            var key = site.key(session, d, freeBuild);
            var plan = layout.finish(key, token, site, freeBuild);
            var current = site.key(session, d, freeBuild);
            preview.publish(plan, plan.terrain() == null ? current : plan.terrain().bind(current));
            girders = countGirders(plan, d);
            build = null;
            LOG.info("Bridge preview ready: name='{}' writes={} structure={}",
                d.name(), plan.writes().size(), d.section().structure());
        } catch (RuntimeException failure) {
            if (preview != null) preview.clear();
            if (failure instanceof BridgeSupports.Problem p) {
                problem = p.cell;
                problemDetail = formatProblemDetail(p);
            }
            issue = diagnostic(failure);
            LOG.warn("Bridge preview failed: name='{}' issue={} cell={} detail={} cause={}: {}",
                d == null ? "null" : d.name(), issue, problem, problemDetail,
                failure.getClass().getSimpleName(), failure.getMessage());
        }
    }

    private static String formatProblemDetail(BridgeSupports.Problem p) {
        if (p == null) return null;
        StringBuilder sb = new StringBuilder();
        if (p.y != null) sb.append("Y=").append(p.y);
        if (p.detail != null && !p.detail.isBlank()) {
            if (!sb.isEmpty()) sb.append(' ');
            sb.append('[').append(p.detail).append(']');
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    static String validationDiagnostic(IllegalArgumentException failure) {
        if (failure instanceof NumberFormatException) return "number_error";
        // Field validation has its own messages. Geometry and terrain use the planner's diagnostics.
        return switch (String.valueOf(failure.getMessage())) {
            case "pier_size", "layout", "approach", "approach_length", "approach_width", "approach_target",
                 "abutment_size", "abutment_type", "abutment", "structure", "spacing", "flange", "twin_height",
                 "wall", "girder_height", "box_width", "material", "budget", "cross_passage", "approach_taper",
                 "approach_overlap", "road_grade", "road_range", "road_source", "railing_edge", "arch_size",
                 "frame_size", "truss_size", "stay_size", "suspension_size", "trestle_size", "cover_size",
                 "alignment", "name", "width", "thickness", "elevation", "spans", "revision", "wing",
                 "step", "light_spacing", "bounds" -> "invalid_" + failure.getMessage();
            default -> diagnostic(failure);
        };
    }

    static String diagnostic(RuntimeException e) {
        return switch (String.valueOf(e.getMessage())) {
            case "track_path", "light_spacing", "cover_size", "trestle_size", "suspension_size", "stay_size", "stay_support", "truss_size", "truss_support", "frame_size", "arch_size", "arch_support", "arch_clearance", "member_alignment", "span_order", "span_zone", "span_main", "span_locked", "span_no_solution", "span_clearance",
                 "profile_grade", "profile_station", "profile_combination", "path_bend", "path_crossing", "path_combination", "railing_edge", "approach_taper", "approach_overlap", "pier_overlap", "contact", "terrain_budget", "no_ground", "pier_water", "pier_blocked", "terrain_changed", "separation", "review_writes", "journal_error", "bounds", "world", "projection", "chunk", "busy", "permission", "material", "protected",
                 "single", "path_required", "integer", "expired", "budget", "pick_line", "changed",
                 "abutment_overlap", "abutment_size", "abutment",
                 "approach_cut", "approach_step", "clearance", "abut_conflict", "approach",
                 "excavation_depth", "excavation_cavity", "excavation_protected",
                 "excavation_support", "excavation_neighbor", "excavation_foundation",
                 "excavation_fluid", "excavation_gravity", "excavation_reach",
                 "excavation_material", "excavation_build_not_available",
                 "approach_target", "geometry_unavailable" -> e.getMessage();
            case "alignment" -> "invalid_alignment";
            default -> "runtime_error";
        };
    }

    void build(Design d) {
        if (!confirming || preview == null || d == null || d.source() != null) {
            LOG.warn("Bridge build skipped: confirming={} preview={} design={} roadSource={}",
                confirming, preview != null, d != null, d != null && d.source() != null);
            return;
        }
        confirming = false;
        try {
            site.ready();
            if (!sameProject()) throw new IllegalArgumentException("expired");
            var base = site.key(session, d, freeBuild);
            var snapshot = terrain();
            var key = snapshot == null ? base : snapshot.bind(base);
            var plan = preview.require(key);
            // Construction eligibility is plan-driven; admitted formal cuts are constructible.
            if (!plan.isEligibleForConstruction(key, preview.token()))
                throw new IllegalArgumentException(
                    plan.hasFormalCuts() ? "excavation_build_not_available" : "expired");
            if (snapshot != null) snapshot.verify(site);
            // Reachability for every cell; overlay type only relaxes restorable for planned water.
            for (var write : plan.writes()) {
                site.checkReachable(write.x(), write.z(), write.y());
                BlockPos pos = new BlockPos(write.x(), write.y(), write.z());
                if (snapshot != null && snapshot.waterAt(write.x(), write.y(), write.z()) != null) {
                    if (!site.authorizeOverlay(pos, snapshot)) throw new IllegalArgumentException("protected");
                } else {
                    site.checkColumn(write.x(), write.z(), write.y(), write.y() + 1);
                }
            }
            LOG.info("Bridge build starting: name='{}' writes={}", d.name(), plan.writes().size());
            var tracks = new HashMap<BlockPos, String>();
            var details = new HashMap<BlockPos, String>();
            plan.roles().forEach((w, role) -> {
                if (role == BridgeProject.Role.TRACK)
                    tracks.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
                else if (BridgePlanner.isDetailRole(role)
                        || role == BridgeProject.Role.RAILING
                        || role == BridgeProject.Role.LIGHT
                        || (role == BridgeProject.Role.DECK_SURFACE && w.state().contains("_slab")))
                    details.put(new BlockPos(w.x(), w.y(), w.z()), w.state());
            });
            for (var pos : tracks.keySet())
                if (!BridgeTrack.isolated(site, pos, tracks)) throw new IllegalArgumentException("clearance");
            var access = new BridgeBuild.Access() {
                public boolean owns(BridgePlacementPlan.Key current) {
                    try {
                        return sameProject() && site.sameWorld(current);
                    } catch (RuntimeException unavailable) {
                        return false;
                    }
                }
                public boolean valid(BridgePlacementPlan.Key current, boolean building) {
                    try {
                        if (!sameProject() || !site.sameWorld(current)
                                || !ctx.projection().checkWorldModificationReadiness().ready()) return false;
                        return !building || (site.projection().toString().equals(current.projection())
                            && session.project().bridges().contains(d));
                    } catch (RuntimeException unavailable) {
                        return false;
                    }
                }
                private BridgeSupports.Looking looking() {
                    return (cell, y) -> {
                        String value = site.observe(new BlockPos(cell.x(), y, cell.z()));
                        return value == null || value.equals("minecraft:air") || value.equals("minecraft:cave_air")
                            ? null : value;
                    };
                }
                public boolean safeToPlace(BlockPos pos) {
                    if (snapshot == null) return true;
                    var cell = new BridgeSupports.Cell(pos.getX(),pos.getZ());
                    try {
                        if (snapshot.safe(site, cell, pos.getY(), looking())) return true;
                        issue = "terrain_changed";
                        problem = cell;
                    } catch (RuntimeException unavailable) {
                        issue = diagnostic(unavailable);
                        problem = unavailable instanceof BridgeSupports.Problem p ? p.cell : cell;
                    }
                    return false;
                }
                public boolean stageReady(List<BlockWrite> upcoming) {
                    if (snapshot == null || upcoming.isEmpty()) return true;
                    var first = upcoming.getFirst().pos();
                    var cell = new BridgeSupports.Cell(first.getX(), first.getZ());
                    try {
                        if (snapshot.stageReady(upcoming, site, looking())) return true;
                        issue = "terrain_changed";
                        problem = snapshot.layout().stations().isEmpty()
                            ? cell : snapshot.layout().stations().getFirst().feet().iterator().next();
                    } catch (RuntimeException unavailable) {
                        issue = diagnostic(unavailable);
                    }
                    return false;
                }
                public boolean structureIntact() {
                    return structureIntactFor(null);
                }
                public boolean structureIntactFor(List<BlockWrite> scope) {
                    if (snapshot == null) return true;
                    try {
                        boolean ok;
                        if (scope == null || scope.isEmpty()) {
                            ok = snapshot.structureIntact(site, looking());
                        } else {
                            var writes = scope.stream()
                                .map(w -> new BridgePlacementPlan.Write(
                                    w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                                .toList();
                            ok = snapshot.supportsFor(site, looking(), writes);
                        }
                        if (!ok) issue = "terrain_changed";
                        return ok;
                    } catch (RuntimeException unavailable) {
                        issue = diagnostic(unavailable);
                        return false;
                    }
                }
                public void admitRedo(List<BlockWrite> remaining) {
                    if (snapshot == null) return;
                    var writes = remaining.stream()
                        .map(w -> new BridgePlacementPlan.Write(w.pos().getX(), w.pos().getY(), w.pos().getZ(), w.blockId()))
                        .toList();
                    snapshot.admit(site, looking(), writes);
                }
                public String before(BlockPos pos) {
                    String expected = tracks.get(pos);
                    if (expected != null) {
                        if (!BridgeTrack.isolated(site, pos, tracks) || !ctx.projection().canPlaceAt(pos)) return null;
                        String current = site.observe(pos);
                        return expected.equals(current) || "minecraft:air".equals(current) ? current : null;
                    }
                    String detailExpected = details.get(pos);
                    if (detailExpected != null) {
                        if (!ctx.projection().canPlaceAt(pos)) return null;
                        String current = site.observe(pos);
                        if (BridgeSite.detailStateMatches(current, detailExpected)) return detailExpected;
                        return site.baseline(pos, snapshot);
                    }
                    return site.baseline(pos, snapshot);
                }
                public boolean observed(BlockPos pos, String state) {
                    if (!site.sameWorld(key)) return false;
                    return site.matchesDetailExpected(pos, state);
                }
            };
            start(new BridgeBuild(ctx.placement(), access, key, PlotI18n.tr("plugin.bridge.history") + " " + d.name()),
                plan, preview.token());
            preview.clear();
            issue = null;
            problem = null;
        } catch (RuntimeException error) {
            preview.clear();
            if (error instanceof BridgeSupports.Problem p) {
                problem = p.cell;
                problemDetail = formatProblemDetail(p);
            }
            issue = diagnostic(error);
            LOG.warn("Bridge build failed: name='{}' issue={} cell={} detail={} cause={}: {}",
                d.name(), issue, problem, problemDetail, error.getClass().getSimpleName(), error.getMessage());
        }
    }

    void start(BridgeBuild job, BridgePlacementPlan plan, java.util.UUID token) {
        if (session != null) job.withJournal(session.recovery());
        job.startOwned(plan, token, ctx.commands());
        build = job;
    }

    BridgeBuild task() {
        // The host may be undoing an older bridge after the last panel task completed.
        if (ctx.commands().pendingCommand() instanceof BridgeBuild replay && replay.ownedHere()) build = replay;
        return build;
    }
    String issue() { return issue; }
    boolean confirming() { return confirming; }
    void confirm(boolean value) { confirming = value; }
    BridgePlacementPlan currentPlan() { return preview == null ? null : preview.current(); }
    int count() { return currentPlan() == null ? 0 : currentPlan().writes().size(); }
}
