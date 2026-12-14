package com.plot.plugin.bridge;

import com.plot.api.geometry.Vec2d;
import com.plot.core.context.PluginContext;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.ui.canvas.CanvasCamera;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import net.minecraft.util.math.BlockPos;
import java.util.Locale;

/** Synchronous bounded preview. Only the host placement queue performs writes. */
final class BridgeRuntime {
    private final PluginContext ctx;
    private final BridgeSession session;
    private final BridgeSite site;
    private final BridgePreview preview;
    private BridgeBuild build;
    private boolean confirming;
    private String issue;
    private int girders;

    static int countGirders(BridgePlacementPlan plan, Design design) {
        double boundary = design.elevation() - design.section().thickness();
        return (int) plan.writes().stream().filter(w -> w.y() < boundary).count();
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
    }

    void dispose() {
        invalidate();
        BridgeBuild active = task();
        if (active != null && active.running()) active.detach();
    }

    void reset() {
        invalidate();
        issue = null;
        if (build != null && !build.running()) build = null;
    }

    private boolean sameProject() {
        var project = ctx.appState().getCurrentProject();
        return project != null && session.matches(project.getId(), project.getFilePath());
    }

    void tick(Design d) {
        if (preview == null || preview.current() == null) return;
        try {
            var key = preview.current().key();
            if (d == null || !sameProject() || !site.sameWorld(key)
                    || !key.bridge().equals(d.id()) || key.revision() != d.revision()
                    || !key.projection().equals(site.projection().toString())) throw new IllegalArgumentException();
        } catch (RuntimeException expired) {
            invalidate();
            issue = "expired";
        }
    }

    Alignment pick() {
        var selection = ctx.appState().getSelectedShapes();
        if (selection.size() != 1 || !(selection.getFirst() instanceof LineShape line))
            throw new IllegalArgumentException("pick_line");
        try {
            site.projection();
            Vec2d a = ctx.coordinates().canvasToMinecraftWorld(line.getStart());
            Vec2d b = ctx.coordinates().canvasToMinecraftWorld(line.getEnd());
            return new Alignment(Space.WORLD_XZ, a.x, a.y, b.x, b.y);
        } catch (RuntimeException unavailable) {
            throw new IllegalArgumentException("projection", unavailable);
        }
    }

    void overlay(Design d, ImDrawList draw, CanvasCamera camera) {
        if (d == null || d.alignment() == null || !ctx.hasWorldServices() || !sameProject()) return;
        var projection = ctx.coordinates().captureProjection();
        if (projection == null || !projection.isValid()) return;
        var outline = SlabPlanner.outline(d);
        java.util.function.BiConsumer<SlabPlanner.Point[], Integer> contour = (polygon, color) -> {
            var points = new Vec2d[4];
            for (int i = 0; i < 4; i++)
                points[i] = camera.worldToScreen(projection.toCanvas(new Vec2d(polygon[i].x(), polygon[i].z())));
            for (int i = 0; i < 4; i++) {
                Vec2d a = points[i], b = points[(i + 1) % 4];
                draw.addLine((float) a.x, (float) a.y, (float) b.x, (float) b.y, color, 2f);
            }
        };
        contour.accept(outline, 0xffb9d594);
        var section = d.section();
        for (var band : BridgePlanner.bands(section, BridgePlanner.cardinal(d.alignment()))) {
            if (band.role() == Role.MAIN_GIRDER && band.depth() == section.thickness())
                contour.accept(SlabPlanner.strip(outline, section.width(), band.start(), band.start() + band.width()),
                    0xffd59e74);
        }
        Alignment line = d.alignment();
        Vec2d a = camera.worldToScreen(projection.toCanvas(new Vec2d(line.x1(), line.z1())));
        Vec2d b = camera.worldToScreen(projection.toCanvas(new Vec2d(line.x2(), line.z2())));
        draw.addLine((float) a.x, (float) a.y, (float) b.x, (float) b.y, 0xffedd77b, 2f);
        draw.addCircleFilled((float) a.x, (float) a.y, 4f, 0xff88f3ff);
        draw.addCircleFilled((float) b.x, (float) b.y, 4f, 0xffb9d594);
        draw.addText((float) ((a.x + b.x) / 2 + 6), (float) ((a.y + b.y) / 2 + 6),
            0xffffffff, String.format(Locale.ROOT, "W %.2f", d.section().width()));
    }

    void refresh(Design d) {
        issue = null;
        confirming = false;
        try {
            if (preview == null || !sameProject()) throw new IllegalArgumentException("world");
            var token = preview.begin();
            var layout = BridgePlanner.prepare(d);
            site.ready();
            var key = site.key(session, d);
            var plan = layout.finish(key, token, site);
            preview.publish(plan, site.key(session, d));
            girders = countGirders(plan, d);
            build = null;
        } catch (RuntimeException failure) {
            if (preview != null) preview.clear();
            issue = diagnostic(failure);
        }
    }

    static String diagnostic(RuntimeException e) {
        return switch (String.valueOf(e.getMessage())) {
            case "separation", "review_writes", "journal_error", "bounds", "world", "projection", "chunk", "busy", "permission", "material", "protected",
                 "single", "path_required", "integer", "expired", "budget", "pick_line", "changed" -> e.getMessage();
            default -> "runtime_error";
        };
    }

    void build(Design d) {
        if (!confirming || preview == null) return;
        confirming = false;
        try {
            site.ready();
            if (!sameProject()) throw new IllegalArgumentException("expired");
            var key = site.key(session, d);
            var plan = preview.require(key);
            // Revalidate the exact list, never rerun scan conversion.
            for (var write : plan.writes()) site.checkColumn(write.x(), write.z(), write.y(), write.y() + 1);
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
                public String before(BlockPos pos) { return site.baseline(pos); }
                public boolean observed(BlockPos pos, String state) {
                    return site.sameWorld(key) && site.observed(pos, state);
                }
            };
            start(new BridgeBuild(ctx.placement(), access, key, PlotI18n.tr("plugin.bridge.history") + " " + d.name()),
                plan, preview.token());
            preview.clear();
            issue = null;
        } catch (RuntimeException error) {
            preview.clear();
            issue = diagnostic(error);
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
    int count() { return preview == null || preview.current() == null ? 0 : preview.current().writes().size(); }
}
