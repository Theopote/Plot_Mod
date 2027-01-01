package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import com.plot.api.world.RoadSectionView;
import com.plot.plugin.ui.PluginJobProgressUi;
import com.plot.plugin.ui.PluginTabScrollUi;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.canvas.CanvasAccess;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiDir;
import imgui.flag.ImGuiFocusedFlags;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiPopupFlags;
import imgui.flag.ImGuiSelectableFlags;
import com.plot.core.context.PluginContext;
import com.plot.core.tool.BaseTool;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import imgui.type.ImString;
import imgui.type.ImInt;
import imgui.type.ImFloat;
import imgui.type.ImBoolean;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import com.plot.plugin.bridge.BridgeSupports.Cell;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** One input buffer per selection. Only explicit commits change the project. */
public final class BridgePanel {
    private final BridgeSession session;
    private final PluginContext host;
    private final BridgeCrossSectionEditor cross = new BridgeCrossSectionEditor();
    private final BridgeSchematicRenderer schematic = new BridgeSchematicRenderer();
    private final BridgeOrbitPreviewRenderer orbitPreview = new BridgeOrbitPreviewRenderer();
    private final BridgePlanInspector inspector = new BridgePlanInspector();
    private final BridgePresetBrowserPanel presetBrowser = new BridgePresetBrowserPanel();
    private final BridgeCanvasInteractionController canvasInteraction = new BridgeCanvasInteractionController();
    private final BridgeCenterlinePickSession centerlinePick = new BridgeCenterlinePickSession();
    private final Set<UUID> selectedBridgeIds = new LinkedHashSet<>();
    private UUID renamingBridgeId;
    private final ImString inlineRenameBuf = new ImString(BridgeProject.NAME_BYTES + 1);
    private boolean inlineRenameFocusPending;
    private Design selected;
    private final BridgeRuntime runtime;
    private boolean disposed;
    private long selectionToken;
    private final EnumMap<Role, ImString> materials = new EnumMap<>(Role.class);
    private final ImString name = new ImString(BridgeProject.NAME_BYTES + 1);
    private final ImString[] coords = fields(4);
    private final BridgePathEditor pathEditor = new BridgePathEditor();
    private BridgePath.Shape pathShape;
    private BridgeSpans spans;
    private final BridgeSpanEditor spanEditor = new BridgeSpanEditor();
    private final ImInt anchorWidth = new ImInt(1), anchorDepth = new ImInt(1);
    private final ImBoolean covered = new ImBoolean(), gabled = new ImBoolean(), walls = new ImBoolean();
    private final ImBoolean decorSmoothGrade = new ImBoolean();
    private final ImBoolean decorPierFooting = new ImBoolean();
    private final ImBoolean decorPortalLights = new ImBoolean();
    private final ImString decorLightState = new ImString(BridgeDecor.DEFAULT_LIGHT, 512);
    private final ImString customPresetName = new ImString(64);
    private boolean savingCustomPreset;
    private String customPresetNotice;
    private final ImInt coverHeight = new ImInt(4), coverPitch = new ImInt(2), coverSpacing = new ImInt(5);
    private final ImString roofState = new ImString(512), postState = new ImString(512);
    private final ImInt bentHeight = new ImInt(5), transomDepth = new ImInt(1);
    private BridgeTrestle.Brace brace = BridgeTrestle.Brace.CROSS;
    private final ImInt sag = new ImInt(4), hangerSpacing = new ImInt(4), anchorHeight = new ImInt(3);
    private BridgeStay.Tower stayTower = BridgeStay.Tower.H;
    private BridgeStay.Pattern stayPattern = BridgeStay.Pattern.FAN;
    private final ImInt towerHeight = new ImInt(16), stayCount = new ImInt(3);
    private BridgeTruss.Pattern trussPattern = BridgeTruss.Pattern.WARREN;
    private BridgeTruss.Placement trussPosition = BridgeTruss.Placement.THROUGH;
    private final ImInt trussHeight = new ImInt(), panels = new ImInt(), chordWidth = new ImInt(), webWidth = new ImInt();
    private final ImBoolean overhead = new ImBoolean();
    private BridgeFrame.Kind frameKind = BridgeFrame.Kind.STRAIGHT;
    private final ImInt frameMin = new ImInt(), frameMax = new ImInt(), transition = new ImInt();
    private final ImInt legHeight = new ImInt(), legWidth = new ImInt(), legDepth = new ImInt(), spread = new ImInt();
    private BridgeArch.Shape archShape = BridgeArch.Shape.PARABOLA;
    private BridgeArch.Web archWeb = BridgeArch.Web.POSTS;
    private final ImInt rise = new ImInt(7), archThickness = new ImInt(2), ribWidth = new ImInt(2), archSpacing = new ImInt(5);
    private final ImBoolean paired = new ImBoolean(true);
    private BridgeProfile profile;
    private final BridgeProfileEditor profileEditor = new BridgeProfileEditor();
    private final ImString[] dimensions = fields(4);
    private Structure structure;
    private final ImInt height = new ImInt(), boxWidth = new ImInt(), wall = new ImInt();
    private final ImInt spacing = new ImInt(), web = new ImInt(), flange = new ImInt();
    private final ImBoolean hollow = new ImBoolean();
    private final ImBoolean piers = new ImBoolean(), automatic = new ImBoolean(), allowWater = new ImBoolean();
    private final ImBoolean abutments = new ImBoolean();
    private final ImBoolean approachOn = new ImBoolean();
    private final ImInt preferred = new ImInt(), manual = new ImInt(), pierWidth = new ImInt(),
        pierDepth = new ImInt(), pierGap = new ImInt(), capWidth = new ImInt(), capDepth = new ImInt(),
        capHeight = new ImInt(), abutWidth = new ImInt(), abutDepth = new ImInt(),
        wingLength = new ImInt(), wingThickness = new ImInt(),
        stepCount = new ImInt(), stepRun = new ImInt(), stepRise = new ImInt(),
        approachLength = new ImInt(), approachWidth = new ImInt(), approachTargetY = new ImInt();
    private final ImFloat wingAngle = new ImFloat();
    private final ImString capState = new ImString(512), pierState = new ImString(512),
        abutState = new ImString(512), approachSurfaceState = new ImString(512),
        approachFillState = new ImString(512);
    private final ImBoolean approachPave = new ImBoolean(true);
    private final ImBoolean approachExcavate = new ImBoolean(false);
    private Pier pierType;
    private AbutmentPlacement abutPlacement = AbutmentPlacement.BOTH;
    private AbutmentType abutType = AbutmentType.STRAIGHT_WALL;
    private ApproachPlacement approachPlacement = ApproachPlacement.BOTH;
    private ApproachWidthMode approachWidthMode = ApproachWidthMode.INHERIT_DECK;
    private ApproachTargetMode approachTargetMode = ApproachTargetMode.AUTO_TERRAIN;
    private boolean deleting;
    private boolean dirty;
    private String error;
    private boolean dismissBackupNotice;
    private static final int MAX_DESIGN_HISTORY = 40;
    private final Deque<Design> designUndoStack = new ArrayDeque<>();
    private final Deque<Design> designRedoStack = new ArrayDeque<>();
    private Section pendingResetSection;
    private String pendingResetPromptKey;
    private RoadSectionView roadView, pendingSync;
    private BridgeRuntime.RoadReview lastComparison;
    private BridgeOwnership.Watch ownershipWatch;
    private int omittedClears = -1;
    private BridgeRoadAudit roadAudit;
    private final ImString roadStart = new ImString(48), roadEnd = new ImString(48);
    private Design frameDraftView;
    private boolean frameDraftComputed;
    private record GeometryInput(Alignment path, double y, Section section, BridgeProfile profile, BridgeSpans spans) {}
    private GeometryInput checked;
    private String geometryIssue;
    private BridgePlanner.Layout cachedLayout;
    /** Theory elevation reference abut height (cells); rise must not cancel against this. */
    static final float REF_ABUT_HEIGHT = 16f;
    static final float ELEV_SPAN_PX = 28f;

    public BridgePanel(BridgeSession session, PluginContext context) {
        this.host = context;
        runtime = new BridgeRuntime(context, session);
        this.session = session;
        select(session.project().bridges().stream().findFirst().orElse(null));
    }

    private static ImString[] fields(int size) {
        ImString[] fields = new ImString[size];
        for (int i = 0; i < size; i++) fields[i] = new ImString(64);
        return fields;
    }

    private static String tr(String key) {
        return PlotI18n.tr("plugin.bridge." + key);
    }

    static boolean fitsNextAction(float remaining, float label, float padding, float spacing) {
        return remaining >= Math.ceil(label) + 2 * padding + spacing;
    }

    private static void nextAction(String key) {
        var style = ImGui.getStyle();
        float right = ImGui.getCursorScreenPosX() + ImGui.getContentRegionAvailX();
        if (fitsNextAction(right - ImGui.getItemRectMaxX(), ImGui.calcTextSize(tr(key)).x,
                style.getFramePaddingX(), style.getItemSpacingX())) ImGui.sameLine();
    }

    static boolean pairSections(float available, float fontSize, float widestTitle) {
        return available >= 8 + 2 * Math.max(12 * fontSize, widestTitle);
    }

    private static void wrappedStatus(int color, String message) {
        BridgeUi.wrapColored(color, message);
    }

    static String resultKey(com.plot.api.world.IBlockPlacementService.ExecutionResult result,
                            boolean replay, boolean orphaned, boolean journalFailed) {
        if (result.cancelled()) return "stopped";
        if (orphaned || journalFailed || !result.unconfirmedIndices().isEmpty()) return "review_result";
        if (replay && result.total() == 0 && result.failed() == 0) return "already_restored";
        return result.isFullSuccess() ? "finished" : "incomplete";
    }

    public boolean hasPendingEdits() { return dirty; }

    public void invalidatePreview() { runtime.invalidate(); }

    public boolean hasUnsettledWork() {
        BridgeBuild task = runtime.task();
        return task != null && (task.running() || task.orphaned()
            || task.result() != null && !task.result().unconfirmedIndices().isEmpty());
    }

    public void dispose() {
        disposed = true;
        cancelCenterlinePick();
        runtime.dispose();
    }

    public void overlay(imgui.ImDrawList draw, com.plot.ui.canvas.CanvasCamera camera) {
        frameDraftComputed = false;
        runtime.tick(selected);
        inspector.expireUnless(runtime.currentPlan());
        Design view = draftView();
        if (view != null) {
            Alignment dragged = canvasInteraction.dragPreviewAlignment(view.id());
            if (dragged != null) {
                try {
                    view = view.edit(view.name(), dragged, view.elevation(), view.section(), view.profile(), view.spans());
                } catch (IllegalArgumentException ignored) {
                    // Keep last valid view when dragged anchor temporarily invalidates spans/profile.
                }
            }
        }
        runtime.overlay(view, draw, camera);
        if (host != null && host.hasWorldServices()) {
            var projection = host.coordinates().captureProjection();
            canvasInteraction.renderOverlay(
                session.project().bridges(),
                view,
                selectedBridgeIds,
                projection,
                draw,
                camera);
        }
    }

    private void invalidateDraftCache() {
        frameDraftComputed = false;
        frameDraftView = null;
    }

    private Design draftView() {
        if (!dirty || selected == null) return selected;
        if (frameDraftComputed) return frameDraftView;
        frameDraftComputed = true;
        try {
            frameDraftView = edited();
        } catch (IllegalArgumentException | ArithmeticException incomplete) {
            frameDraftView = null;
        }
        return frameDraftView;
    }

    public void cancelDelete() {
        deleting = false;
        renamingBridgeId = null;
        canvasInteraction.reset();
    }

    private void clearComparison() {
        lastComparison = null;
        ownershipWatch = null;
        omittedClears = -1;
        roadAudit = null;
    }

    private static int familyIndexFor(Section section) {
        if (section == null) return 0;
        if (section.cover() != null) return 7;
        return switch (section.structure()) {
            case BEAM_SLAB, BEAM_BOX, BEAM_TWIN_GIRDER -> 0;
            case ARCH -> 1;
            case FRAME -> 2;
            case TRUSS -> 3;
            case STAYED -> 4;
            case SUSPENSION -> 5;
            case TRESTLE -> 6;
        };
    }

    private void select(Design d) {
        boolean bridgeChanged = d == null || selected == null || !d.id().equals(selected.id());
        if (bridgeChanged) {
            designUndoStack.clear();
            designRedoStack.clear();
        }
        clearComparison();
        pendingSync = null;
        pendingResetSection = null;
        pendingResetPromptKey = null;
        runtime.reset();
        selectionToken++;
        selected = d;
        selectedBridgeIds.clear();
        if (d != null) {
            selectedBridgeIds.add(d.id());
        }
        renamingBridgeId = null;
        canvasInteraction.clearAnchorSelection();
        deleting = dirty = false;
        error = null;
        invalidateDraftCache();
        if (d == null) return;
        loadSection(d.section(), true);
        name.set(d.name());
        Alignment a = d.alignment();
        pathEditor.reset();
        spanEditor.reset();
        spans = d.spans();
        profileEditor.reset();
        profile = d.profile();
        pathShape = a == null ? null : a.shape();
        if (a != null) {
            coords[0].set(fmt2(a.x1()));
            coords[1].set(fmt2(a.z1()));
            coords[2].set(fmt2(a.x2()));
            coords[3].set(fmt2(a.z2()));
        } else {
            for (var c : coords) c.set("");
        }
        dimensions[0].set(fmt2(d.elevation()));
    }

    void choose(Section preset, boolean reset) {
        if (!reset && structure == preset.structure()) return;
        Section effective = preset;
        String fitError = null;
        if (reset && selected != null) {
            try {
                Alignment a = draftAlignment();
                if (a != null) {
                    double elev = selected.elevation();
                    try { elev = number(dimensions[0]); } catch (NumberFormatException ignored) {}
                    Design probe = selected.edit(selected.name(), a, elev, preset, null, null);
                    effective = BridgePathFit.autoFitIfNeeded(probe);
                }
            } catch (RuntimeException failure) {
                effective = preset;
                fitError = "autofit_failed";
            }
        }
        selectionToken++;
        loadSection(effective, reset);
        if (reset && effective.structure().straightLevelOnly()) {
            profile = null;
            profileEditor.reset();
        }
        dirty = true;
        invalidateDraftCache();
        error = fitError;
    }

    private void loadSection(Section s, boolean reset) {
        structure = s.structure();
        if (reset) { materials.clear(); cross.load(s.crossSection()); }
        materials.keySet().retainAll(structure.roles());
        for (Role role : structure.roles()) {
            if (materials.containsKey(role)) continue;
            String value = s.materials().get(role);
            ImString field = new ImString(Math.max(512, value.length() + 1));
            field.set(value);
            materials.put(role, field);
        }
        if (reset) {
            var spec = s.support();
            piers.set(spec != null);
            automatic.set(spec == null || spec.mode() == LayoutMode.AUTO);
            manual.set(s.spanCount());
            preferred.set(spec == null || !automatic.get() ? 24 : spec.preferredSpan());
            pierType = spec == null ? Pier.SINGLE : spec.type();
            pierWidth.set(spec == null ? 3 : spec.width());
            pierDepth.set(spec == null ? 2 : spec.depth());
            pierGap.set(spec == null || spec.type() != Pier.DOUBLE ? 5 : spec.spacing());
            capWidth.set(spec == null ? 7 : spec.capWidth());
            capDepth.set(spec == null ? 2 : spec.capDepth());
            capHeight.set(spec == null ? 1 : spec.capHeight());
            capState.set(spec == null ? "minecraft:gray_concrete" : spec.capMaterial());
            pierState.set(spec == null ? "minecraft:stone_bricks" : spec.pierMaterial());
            allowWater.set(spec == null || spec.allowWater());
            var abut = s.abutment();
            abutments.set(abut != null && abut.enabled());
            abutPlacement = abut == null || !abut.enabled() ? AbutmentPlacement.BOTH : abut.placement();
            abutType = abut == null ? AbutmentType.STRAIGHT_WALL : abut.type();
            int defaultW = Math.max(1, Math.min(64, (int) Math.round(s.width())));
            abutWidth.set(abut == null || !abut.enabled() ? defaultW : Math.min(64, abut.width()));
            abutDepth.set(abut == null || !abut.enabled() ? 2 : abut.depth());
            abutState.set(abut == null || abut.material() == null ? "minecraft:stone_bricks" : abut.material());
            var wing = abut == null || abut.wing() == null ? WingSpec.DEFAULTS : abut.wing();
            wingLength.set(wing.length());
            wingAngle.set((float) wing.angleDeg());
            wingThickness.set(wing.thickness());
            var step = abut == null || abut.step() == null ? StepSpec.DEFAULTS : abut.step();
            stepCount.set(step.count());
            stepRun.set(step.run());
            stepRise.set(step.rise());
            var ap = s.approach();
            approachOn.set(ap != null && ap.enabled());
            approachPlacement = ap == null || !ap.enabled() ? ApproachPlacement.BOTH : ap.placement();
            approachLength.set(ap == null || !ap.enabled() ? 12 : ap.length());
            approachWidthMode = ap == null || ap.widthMode() == null
                ? ApproachWidthMode.INHERIT_DECK : ap.widthMode();
            approachWidth.set(ap == null || ap.width() == null
                ? Math.max(1, (int) Math.round(s.width())) : ap.width());
            approachTargetMode = ap == null || ap.targetMode() == null
                ? ApproachTargetMode.AUTO_TERRAIN : ap.targetMode();
            approachTargetY.set(ap == null || ap.targetElevation() == null
                ? (selected != null ? (int) Math.round(selected.elevation()) : 64)
                : (int) Math.round(ap.targetElevation()));
            String deckSurface = s.materials().getOrDefault(Role.DECK_SURFACE, "minecraft:smooth_stone");
            approachSurfaceState.set(ap == null || ap.surfaceMaterial() == null || ap.surfaceMaterial().isBlank()
                ? deckSurface : ap.surfaceMaterial());
            approachFillState.set(ap == null || ap.fillMaterial() == null || ap.fillMaterial().isBlank()
                ? "minecraft:stone_bricks" : ap.fillMaterial());
            approachPave.set(ap == null || ap.shouldPave());
            approachExcavate.set(ap != null && ap.allowsExcavationAnalysis());
            dimensions[1].set(Integer.toString(spec == null ? s.spanCount() : 1));
            dimensions[2].set(fmt2(s.width()));
            dimensions[3].set(fmt2(s.thickness()));
        }
        height.set(s.girderHeight());
        if (reset) {
            var cover = s.cover();
            covered.set(cover != null);
            gabled.set(cover != null && cover.gabled());
            walls.set(cover != null && cover.walls());
            coverHeight.set(cover == null ? 4 : cover.height());
            coverPitch.set(cover == null || !cover.gabled() ? 2 : cover.rise());
            coverSpacing.set(cover == null ? 5 : cover.spacing());
            roofState.set(cover == null ? "minecraft:spruce_planks" : cover.roof());
            postState.set(cover == null ? "minecraft:oak_planks" : cover.post());
            var decor = s.decor();
            decorSmoothGrade.set(decor != null && decor.smoothGrade());
            decorPierFooting.set(decor != null && decor.pierFooting());
            decorPortalLights.set(decor != null && decor.portalLights());
            decorLightState.set(decor == null ? BridgeDecor.DEFAULT_LIGHT : decor.resolvedLightMaterial());
        }
        if (s.trestle() != null) {
            brace = s.trestle().brace();
            bentHeight.set(s.trestle().height());
            transomDepth.set(s.trestle().beamDepth());
        }
        if (s.stay() != null) {
            stayTower = s.stay().tower();
            stayPattern = s.stay().pattern();
            towerHeight.set(s.stay().height());
            stayCount.set(s.stay().count());
            if (s.stay().suspension() != null) {
                var cable = s.stay().suspension();
                sag.set(cable.sag());
                hangerSpacing.set(cable.spacing());
                anchorHeight.set(cable.anchorHeight());
                anchorWidth.set(cable.anchorWidth());
                anchorDepth.set(cable.anchorDepth());
            }
        }
        if (s.truss() != null) {
            var t = s.truss();
            trussPattern = t.pattern();
            trussPosition = t.placement();
            trussHeight.set(t.height());
            panels.set(t.panels());
            chordWidth.set(t.chordWidth());
            webWidth.set(t.webWidth());
            overhead.set(t.overhead());
        }
        if (s.frame() != null) {
            var f = s.frame();
            frameKind = f.kind();
            frameMin.set(f.minimum());
            frameMax.set(f.maximum());
            transition.set(f.transition());
            legHeight.set(f.legHeight());
            legWidth.set(f.legWidth());
            legDepth.set(f.legDepth());
            spread.set(f.spread());
        }
        if (s.arch() != null) {
            var arch = s.arch();
            archShape = arch.shape();
            archWeb = arch.web();
            rise.set(arch.rise());
            archThickness.set(arch.thickness());
            ribWidth.set(arch.ribWidth());
            paired.set(arch.paired());
            archSpacing.set(arch.spacing());
        }
        if (s.box() != null) {
            boxWidth.set(s.box().width());
            hollow.set(s.box().hollow());
            wall.set(s.box().hollow() ? s.box().wall() : 1);
        }
        if (s.twin() != null) {
            spacing.set(s.twin().spacing());
            web.set(s.twin().web());
            flange.set(s.twin().flange());
        }
    }

    boolean canUndoDesign() { return canReplayDesign(designUndoStack); }
    boolean canRedoDesign() { return canReplayDesign(designRedoStack); }

    private boolean canReplayDesign(Deque<Design> from) {
        return !dirty && selected != null && !from.isEmpty() && selected.id().equals(from.peek().id())
            && session.project().bridges().contains(selected) && runtime.designEditsAllowed();
    }

    boolean undoDesign() {
        return applyHistoryDesign(designUndoStack, designRedoStack);
    }

    boolean redoDesign() {
        return applyHistoryDesign(designRedoStack, designUndoStack);
    }

    private boolean applyHistoryDesign(Deque<Design> from, Deque<Design> to) {
        if (!canReplayDesign(from)) return false;
        var target = from.peek();
        try {
            // A road sync changes the source snapshot together with the geometry.
            Design rewritten = null;
            if (target != null) {
                rewritten = new Design(selected.id(), Math.incrementExact(selected.revision()),
                    target.name(), target.alignment(), target.elevation(), target.section(), target.profile(),
                    target.spans(), target.source());
            }
            session.commit(session.project().replace(rewritten));
            from.pop();
            to.push(selected);
            select(rewritten);
            return true;
        } catch (IOException failure) {
            error = "save_error";
            LoggerFactory.getLogger(BridgePanel.class).error("Cannot save bridge history state", failure);
            return false;
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            error = "invalid_revision";
            return false;
        }
    }

    private static String fmt2(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    /** 撤销 / 重做（及可选「撤销建造」）等宽并排占满一行。 */
    private void renderDesignHistoryToolbar() {
        boolean showWorldUndo = runtime.canUndoWorldBuild();
        int count = showWorldUndo ? 3 : 2;
        float spacing = ImGui.getStyle().getItemSpacingX();
        float buttonWidth = Math.max(1f, (ImGui.getContentRegionAvailX() - spacing * (count - 1)) / count);

        ImGui.beginDisabled(!canUndoDesign());
        if (ImGui.button(tr("undo_action") + "##design_undo", buttonWidth, 0)) undoDesign();
        ImGui.endDisabled();
        if (dirty && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            UIUtils.setTooltip(tr("tip_undo_dirty"));
        }

        ImGui.sameLine();
        ImGui.beginDisabled(!canRedoDesign());
        if (ImGui.button(tr("redo_action") + "##design_redo", buttonWidth, 0)) redoDesign();
        ImGui.endDisabled();
        if (dirty && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            UIUtils.setTooltip(tr("tip_undo_dirty"));
        }

        if (showWorldUndo) {
            ImGui.sameLine();
            if (ImGui.button(tr("undo_world_build") + "##top_undo_world", buttonWidth, 0)) {
                runtime.undoLastWorldBuild();
            }
            if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_undo_world_build"));
        }
    }

    /**
     * 顶部固定桥梁切换条：多桥时两侧箭头 + 中间下拉（对齐道路编辑区选择器）。
     * 有未应用草稿时禁用切换，避免悄悄丢弃编辑。
     */
    private void renderBridgeSelector() {
        List<Design> bridges = session.project().bridges();
        if (bridges.isEmpty()) {
            return;
        }
        String preview = selected != null
            ? (name.get().isBlank() ? selected.name() : name.get())
            : tr("select");
        UUID currentId = selected != null ? selected.id() : null;
        boolean canSwitch = !dirty && !deleting;
        float spacing = ImGui.getStyle().getItemSpacingX();
        boolean showNav = bridges.size() > 1;
        float comboWidth = ImGui.getContentRegionAvailX();
        if (showNav) {
            float navWidth = ImGui.getFrameHeight();
            comboWidth = Math.max(48f, comboWidth - navWidth * 2f - spacing * 2f);
            ImGui.beginDisabled(!canSwitch);
            if (ImGui.arrowButton("##bridge_nav_prev", ImGuiDir.Left)) {
                Design prev = adjacentBridge(bridges, currentId, -1);
                if (prev != null) select(prev);
            }
            ImGui.endDisabled();
            if (!canSwitch && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                UIUtils.setTooltip(tr("tip_undo_dirty"));
            }
            ImGui.sameLine(0f, spacing);
        }

        String comboLabel = "##bridge_selector_combo";
        ImGui.beginDisabled(!canSwitch);
        ImGui.setNextItemWidth(Math.max(1f, comboWidth));
        if (ImGui.beginCombo(comboLabel, preview)) {
            for (Design candidate : bridges) {
                boolean isSelected = candidate.id().equals(currentId);
                if (ImGui.selectable(candidate.name() + "##bridge_" + candidate.id(), isSelected)) {
                    if (!isSelected) select(candidate);
                }
                if (isSelected) ImGui.setItemDefaultFocus();
            }
            ImGui.endCombo();
        }
        ImGui.endDisabled();
        if (!canSwitch && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            UIUtils.setTooltip(tr("tip_undo_dirty"));
        }

        if (showNav) {
            ImGui.sameLine(0f, spacing);
            ImGui.beginDisabled(!canSwitch);
            if (ImGui.arrowButton("##bridge_nav_next", ImGuiDir.Right)) {
                Design next = adjacentBridge(bridges, currentId, 1);
                if (next != null) select(next);
            }
            ImGui.endDisabled();
            if (!canSwitch && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                UIUtils.setTooltip(tr("tip_undo_dirty"));
            }
        }
        ImGui.spacing();
    }

    private static Design adjacentBridge(List<Design> bridges, UUID currentId, int delta) {
        if (bridges == null || bridges.isEmpty() || currentId == null) {
            return null;
        }
        int index = -1;
        for (int i = 0; i < bridges.size(); i++) {
            if (currentId.equals(bridges.get(i).id())) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            return null;
        }
        return bridges.get(Math.floorMod(index + delta, bridges.size()));
    }

    private static float equalButtonWidth(int count) {
        float spacing = ImGui.getStyle().getItemSpacingX();
        return Math.max(1f, (ImGui.getContentRegionAvailX() - spacing * Math.max(0, count - 1)) / Math.max(1, count));
    }

    /** æ¡¥æ¢åè¡¨ï¼æ¹å + æ°å»º/å¯æ¬/å é¤ï¼åæ¢å·²ä¸ç§»å°æ ç­¾é¡¶é¨ä¸æï¼ã */
    private String bridgeListRowSummary(Design candidate) {
        if (candidate == null) return "";
        String type = tr(candidate.section().structure().name());
        if (candidate.alignment() == null) {
            return type + " · " + tr("list_no_path");
        }
        double len = BridgeOverviewRenderer.bridgeLength(candidate);
        return type + " · " + String.format(Locale.ROOT, "%.2fm", len)
            + " · " + BridgeSpans.count(candidate) + tr("summary_spans_unit")
            + " · Y" + fmt2(candidate.elevation());
    }

    private void retainValidBridgeSelection() {
        List<Design> bridges = session.project().bridges();
        Set<UUID> valid = new LinkedHashSet<>();
        for (Design b : bridges) {
            valid.add(b.id());
        }
        selectedBridgeIds.retainAll(valid);
        if (renamingBridgeId != null && !valid.contains(renamingBridgeId)) {
            renamingBridgeId = null;
        }
    }

    private void handleBridgeSelectionClick(Design candidate, boolean ctrl) {
        if (candidate == null || dirty || deleting) {
            return;
        }
        if (!ctrl) {
            if (selected == null || !candidate.id().equals(selected.id())) {
                select(candidate);
            } else {
                selectedBridgeIds.clear();
                selectedBridgeIds.add(candidate.id());
            }
            return;
        }
        if (selectedBridgeIds.contains(candidate.id())) {
            selectedBridgeIds.remove(candidate.id());
            if (selected != null && candidate.id().equals(selected.id()) && !selectedBridgeIds.isEmpty()) {
                UUID nextId = selectedBridgeIds.iterator().next();
                Design next = session.project().bridges().stream()
                    .filter(b -> b.id().equals(nextId))
                    .findFirst()
                    .orElse(null);
                if (next != null) {
                    Set<UUID> preserved = new LinkedHashSet<>(selectedBridgeIds);
                    select(next);
                    selectedBridgeIds.clear();
                    selectedBridgeIds.addAll(preserved);
                }
            }
        } else {
            selectedBridgeIds.add(candidate.id());
            if (selected == null) {
                Set<UUID> preserved = new LinkedHashSet<>(selectedBridgeIds);
                select(candidate);
                selectedBridgeIds.clear();
                selectedBridgeIds.addAll(preserved);
            }
        }
    }

    private void beginInlineRename(Design target) {
        if (target == null || dirty || deleting) {
            return;
        }
        renamingBridgeId = target.id();
        inlineRenameBuf.set(target.name());
        inlineRenameFocusPending = true;
    }

    private void commitInlineRename(Design target, String rawName) {
        renamingBridgeId = null;
        if (target == null || rawName == null) {
            return;
        }
        String trimmed = rawName.strip();
        if (trimmed.isEmpty() || trimmed.equals(target.name())) {
            return;
        }
        if (selected != null && target.id().equals(selected.id())) {
            Set<UUID> preserved = new LinkedHashSet<>(selectedBridgeIds);
            edit(() -> target.edit(trimmed, target.alignment(), target.elevation(),
                target.section(), target.profile(), target.spans()));
            if (!preserved.isEmpty()) {
                selectedBridgeIds.clear();
                selectedBridgeIds.addAll(preserved);
                retainValidBridgeSelection();
            }
            return;
        }
        if (!runtime.designEditsAllowed()) {
            error = "busy";
            return;
        }
        try {
            Design renamed = target.edit(trimmed, target.alignment(), target.elevation(),
                target.section(), target.profile(), target.spans());
            session.commit(session.project().replace(renamed));
        } catch (IOException failure) {
            error = "save_error";
            LoggerFactory.getLogger(BridgePanel.class).error("Cannot rename bridge", failure);
        } catch (IllegalArgumentException invalid) {
            error = BridgeRuntime.validationDiagnostic(invalid);
        }
    }

    private void deleteSelectedBridges() {
        retainValidBridgeSelection();
        if (selectedBridgeIds.isEmpty()) {
            deleting = false;
            return;
        }
        BridgeProject remaining = session.project();
        for (UUID id : List.copyOf(selectedBridgeIds)) {
            remaining = remaining.remove(id);
        }
        Design next = (selected != null && !selectedBridgeIds.contains(selected.id()))
            ? remaining.bridges().stream().filter(b -> b.id().equals(selected.id())).findFirst().orElse(null)
            : remaining.bridges().stream().findFirst().orElse(null);
        commit(remaining, next);
    }

    private void commitCanvasAnchorDrag(Alignment updated) {
        if (selected == null || updated == null) {
            return;
        }
        Set<UUID> preserved = new LinkedHashSet<>(selectedBridgeIds);
        edit(() -> {
            Design base = selected;
            BridgeProfile nextProfile = base.profile();
            BridgeSpans nextSpans = base.spans();
            try {
                return base.edit(base.name(), updated, base.elevation(), base.section(), nextProfile, nextSpans);
            } catch (IllegalArgumentException invalid) {
                // Anchor drag changed span/profile bounds; fall back to default spans/profile if needed.
                return base.edit(base.name(), updated, base.elevation(), base.section(), null, null);
            }
        });
        if (!preserved.isEmpty()) {
            selectedBridgeIds.clear();
            selectedBridgeIds.addAll(preserved);
            retainValidBridgeSelection();
        }
    }

    private void renderBridgeListCard() {
        retainValidBridgeSelection();
        List<Design> bridges = session.project().bridges();
        boolean canSwitch = !dirty && !deleting;
        if (!bridges.isEmpty()) {
            double totalLength = 0.0;
            for (Design b : bridges) {
                totalLength += BridgeOverviewRenderer.bridgeLength(b);
            }
            BridgeUi.wrapColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.bridge.overview_stats", bridges.size(), fmt2(totalLength)));

            UUID selectedId = selected != null ? selected.id() : null;
            BridgeOverviewRenderer.renderOverviewMap(
                bridges,
                selectedId,
                canSwitch,
                tr("tip_undo_dirty"),
                clicked -> handleBridgeSelectionClick(clicked, ImGui.getIO().getKeyCtrl()));
            ImGui.spacing();

            // Toolbar: 全选 / 清空 / 删除 + 已选计数
            ImGui.beginDisabled(!canSwitch);
            if (ImGui.smallButton(tr("select_all") + "##bridge_select_all")) {
                selectedBridgeIds.clear();
                for (Design b : bridges) {
                    selectedBridgeIds.add(b.id());
                }
            }
            ImGui.sameLine();
            if (ImGui.smallButton(tr("clear_selection") + "##bridge_clear_sel")) {
                selectedBridgeIds.clear();
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            boolean deleteDisabled = !canSwitch || centerlinePick.isActive() || selectedBridgeIds.isEmpty();
            if (deleteDisabled) ImGui.beginDisabled();
            String deleteLabel = selectedBridgeIds.size() > 1
                ? PlotI18n.tr("plugin.bridge.delete_selected", selectedBridgeIds.size())
                : tr("delete");
            if (ImGui.smallButton(deleteLabel + "##bridge_list_delete")) {
                deleting = true;
            }
            if (deleteDisabled && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                UIUtils.setTooltip(dirty ? tr("tip_manage_dirty") : tr("tip_select_to_delete"));
            }
            if (deleteDisabled) ImGui.endDisabled();
            BridgeUi.wrapColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.bridge.selection_count", selectedBridgeIds.size(), bridges.size()));

            // Thumb height == name+summary text column; left inset uses child WindowPadding (road list).
            float rowH = BridgeOverviewRenderer.thumbnailHeight() + ImGui.getStyle().getItemSpacingY();
            float padY = ImGui.getStyle().getWindowPaddingY() * 2f;
            float listH = Math.min(220f, Math.max(rowH + padY, bridges.size() * rowH + padY));
            if (ImGui.beginChild("##bridge_list_rows", 0f, listH, true)) {
                for (Design candidate : bridges) {
                    boolean isRowSelected = selectedBridgeIds.contains(candidate.id());
                    boolean isRenaming = candidate.id().equals(renamingBridgeId);
                    String scope = candidate.id().toString();
                    ImGui.pushID(scope);
                    boolean thumbClicked = BridgeOverviewRenderer.renderThumbnail(candidate, isRowSelected, scope);
                    if (thumbClicked && canSwitch) {
                        handleBridgeSelectionClick(candidate, ImGui.getIO().getKeyCtrl());
                    }
                    if (!canSwitch && ImGui.isItemHovered()) {
                        UIUtils.setTooltip(tr("tip_undo_dirty"));
                    }
                    // Default item spacing — same as road path list thumb → text.
                    ImGui.sameLine();
                    ImGui.beginGroup();
                    if (isRenaming) {
                        if (inlineRenameFocusPending) {
                            ImGui.setKeyboardFocusHere();
                            inlineRenameFocusPending = false;
                        }
                        ImGui.setNextItemWidth(Math.max(60f, ImGui.getContentRegionAvailX()));
                        boolean enter = ImGui.inputText(
                            "##bridge_inline_rename_" + scope,
                            inlineRenameBuf,
                            ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll);
                        if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
                            renamingBridgeId = null;
                        } else if (enter || ImGui.isItemDeactivatedAfterEdit()) {
                            commitInlineRename(candidate, inlineRenameBuf.get());
                        } else if (!ImGui.isItemActive() && ImGui.isMouseClicked(0)) {
                            renamingBridgeId = null;
                        }
                    } else {
                        if (ImGui.selectable(
                                candidate.name() + "##bridge_row_" + scope,
                                isRowSelected,
                                ImGuiSelectableFlags.AllowDoubleClick)) {
                            if (ImGui.isMouseDoubleClicked(0) && canSwitch) {
                                beginInlineRename(candidate);
                            } else if (canSwitch) {
                                handleBridgeSelectionClick(candidate, ImGui.getIO().getKeyCtrl());
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            UIUtils.setTooltip(canSwitch ? tr("tip_double_click_rename") : tr("tip_undo_dirty"));
                        }
                        if (canSwitch && ImGui.beginPopupContextItem(
                                "bridge_row_ctx_" + scope, ImGuiPopupFlags.MouseButtonRight)) {
                            if (ImGui.menuItem(tr("rename"))) {
                                beginInlineRename(candidate);
                            }
                            if (ImGui.menuItem(tr("delete"))) {
                                selectedBridgeIds.clear();
                                selectedBridgeIds.add(candidate.id());
                                deleting = true;
                            }
                            ImGui.endPopup();
                        }
                    }
                    BridgeUi.wrapColored(PluginUiColors.HINT_GRAY, bridgeListRowSummary(candidate));
                    ImGui.endGroup();
                    ImGui.popID();
                }
            }
            ImGui.endChild();
            ImGui.spacing();
        }
        if (deleting) {
            float buttonW = equalButtonWidth(2);
            if (ImGui.button(tr("remove") + "##bridge_list_remove", buttonW, 0f)) {
                deleteSelectedBridges();
            }
            ImGui.sameLine();
            if (ImGui.button(tr("cancel") + "##bridge_list_cancel", buttonW, 0f)) deleting = false;
            String confirmMsg = selectedBridgeIds.size() > 1
                ? PlotI18n.tr("plugin.bridge.confirm_delete_many", selectedBridgeIds.size())
                : tr("confirm");
            wrappedStatus(PluginUiColors.WARNING, confirmMsg);
        } else if (selected == null) {
            wrappedStatus(PluginUiColors.HINT_GRAY, tr("empty_pick_hint"));
        }
    }

    public void render() {
        invalidateDraftCache();
        runtime.tick(selected);
        tickCenterlinePick();
        if (host != null && host.hasWorldServices() && host.appState() != null) {
            var projection = host.coordinates().captureProjection();
            boolean interact = !dirty && !deleting && !centerlinePick.isActive();
            canvasInteraction.tick(
                CanvasAccess.get(),
                host.appState(),
                projection,
                session.project().bridges(),
                selected,
                interact,
                interact,
                this::handleBridgeSelectionClick,
                this::commitCanvasAnchorDrag);
        }
        if (session.temporary()) wrappedStatus(PluginUiColors.HINT_GRAY, tr("temporary"));
        if (session.recoveredFromBackup() && !dismissBackupNotice) {
            wrappedStatus(PluginUiColors.WARNING, tr("recovered_from_backup"));
            if (ImGui.button(tr("ack") + "##bridge_bak_ack")) dismissBackupNotice = true;
        }
        ImGui.pushID("bridge_designer");
        try {
            if (selected != null) {
                if (ImGui.isWindowFocused(ImGuiFocusedFlags.RootAndChildWindows)
                        && !ImGui.getIO().getWantTextInput() && ImGui.getIO().getKeyCtrl()) {
                    if (ImGui.isKeyPressed(ImGuiKey.Z, false)) {
                        if (ImGui.getIO().getKeyShift()) redoDesign();
                        else undoDesign();
                    } else if (ImGui.isKeyPressed(ImGuiKey.Y, false)) {
                        redoDesign();
                    }
                }
                // 顶部固定工具栏与桥梁切换条；改名在「路径 → 桥梁列表」
                renderDesignHistoryToolbar();
            }
            renderBridgeSelector();
            if (dirty) {
                wrappedStatus(PluginUiColors.WARNING, tr("pending"));
                float actionW = equalButtonWidth(2);
                if (primaryButton(tr("apply"), actionW)) edit(this::edited);
                ImGui.sameLine();
                if (ImGui.button(tr("discard"), actionW, 0f)) select(selected);
            }
            if ("save_error".equals(error) && session.failure() == null) error = null;
            if (error != null) wrappedStatus(PluginUiColors.ERROR, tr(error));
            if (selected != null || dirty) ImGui.separator();
            if (ImGui.beginTabBar("##bridge_tabs", 0)) {
                PluginTabScrollUi.renderTab("plugin.bridge.path", "##path", this::path);
                PluginTabScrollUi.renderTab("plugin.bridge.design", "##design", this::design);
                PluginTabScrollUi.renderTab("plugin.bridge.components", "##components", this::components);
                PluginTabScrollUi.renderTab("plugin.bridge.generate", "##generate", this::generate);
                ImGui.endTabBar();
            }
            if (selected != null) {
                var grade = profileEditor.renderPopup(this::draftView, runtime);
                if (grade != null) {
                    dimensions[0].set(Integer.toString(grade.start()));
                    profile = grade.profile();
                    dirty = true;
                    invalidateDraftCache();
                }
                var pathEdit = pathEditor.renderPopup(() -> {
                    Design v = draftView();
                    return v != null ? v.section().width() : (selected != null ? selected.section().width() : 7.0);
                }, runtime::pick);
                if (pathEdit != null) {
                    applyPathEdit(pathEdit);
                }
                var layoutEdit = spanEditor.renderPopup();
                if (layoutEdit != null) {
                    spans = layoutEdit.spans();
                    dirty = true;
                    invalidateDraftCache();
                }
                if (cross.renderPopup(dimensions[2], materials.get(Role.DECK_SURFACE).get())) {
                    dirty = true;
                    invalidateDraftCache();
                }
            }
        } finally {
            // Do not clear geometry/analysis/Ghost every dirty frame — only on explicit discard/apply.
            ImGui.popID();
        }
        if (selected != null) {
            Alignment currentAlignment = selected.alignment();
            try {
                Alignment draft = draftAlignment();
                if (draft != null) currentAlignment = draft;
            } catch (IllegalArgumentException ignored) {
                // Keep saved alignment when coordinate fields are temporarily incomplete.
            }
            // Preset browser「应用」已是明确确认，勿再因 dirty/自定义而只排队不落地。
            presetBrowser.render(
                currentAlignment,
                preset -> {
                    pendingResetSection = null;
                    pendingResetPromptKey = null;
                    choose(preset, true);
                },
                preset -> {
                    pendingResetSection = null;
                    pendingResetPromptKey = null;
                    pathShape = null;
                    pathEditor.reset();
                    choose(preset, true);
                });
        }
    }

    private boolean hasDesign() {
        if (selected == null) BridgeUi.wrap(tr("empty"));
        return selected != null;
    }

    private void roadImport() {
        var source = runtime.selectedRoad();
        var old = selected == null ? null : selected.source();
        if (source != roadView) {
            pendingSync = null;
            roadView = source;
            if (source != null) {
                roadStart.set(fmt2(source.from()));
                roadEnd.set(fmt2(source.to()));
            }
        }
        if (old != null) {
            BridgeUi.wrap(tr("road_only"));
            ImGui.textUnformatted(old.edge() + "  " + fmt2(old.from()) + " – " + fmt2(old.to()));
            if (ImGui.button(tr("road_detach_buildable") + "##road_detach_path")) {
                detachRoadBridge();
                return;
            }
            if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_road_detach_buildable"));
            var status = BridgeRoadImport.syncStatus(old, source);
            if (status == BridgeRoadImport.SyncStatus.UNAVAILABLE) BridgeUi.wrap(tr("road_source"));
            else if (status == BridgeRoadImport.SyncStatus.OUT_OF_RANGE) BridgeUi.wrap(tr("invalid_road_range"));
            else {
                if (status == BridgeRoadImport.SyncStatus.CHANGED)
                    BridgeUi.wrap(tr("road_changed"));
                if (source != null) {
                    ImGui.textUnformatted("Y " + old.surfaceAt(old.from()) + " → " + source.surfaceAt(old.from())
                        + "   " + tr("width") + " " + old.totalWidth() + " → " + source.totalWidth());
                }
                if (pendingSync == null) {
                    if (ImGui.button(tr("road_sync"))) pendingSync = source;
                } else {
                    BridgeUi.wrap(tr("road_replace"));
                    if (ImGui.button(tr("apply"))) {
                        if (pendingSync == runtime.selectedRoad())
                            edit(() -> BridgeRoadImport.resync(selected, source));
                        else error = "road_source";
                        pendingSync = null;
                        return;
                    }
                    nextAction("cancel");
                    if (ImGui.button(tr("cancel"))) pendingSync = null;
                }
            }
        }
        if (source == null || pendingSync != null) {
            if (old == null && source == null) {
                wrappedStatus(PluginUiColors.HINT_GRAY, tr("road_import_prereq_hint"));
            }
            return;
        }
        ImGui.textUnformatted(tr("road_import") + "  " + source.edge());
        ImGui.inputText(tr("road_from"), roadStart);
        ImGui.inputText(tr("road_to"), roadEnd);
        try {
            var slice = source.slice(number(roadStart), number(roadEnd));
            if (slice.bands().palette() != null) BridgeUi.wrap(tr("road_palette"));
            var alignment = BridgeRoadImport.path(slice);
            ImGui.textUnformatted(String.format(Locale.ROOT, "XZ (%.2f, %.2f) → (%.2f, %.2f)   Y %d → %d",
                alignment.x1(), alignment.z1(), alignment.x2(), alignment.z2(), slice.surfaceAt(slice.from()), slice.surfaceAt(slice.to())));
            if (ImGui.button(tr("road_import"))) {
                if (source == runtime.selectedRoad())
                    add(BridgeRoadImport.create(tr("default_name") + " " + (session.project().bridges().size() + 1), slice));
                else error = "road_source";
            }
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            BridgeUi.wrap(tr("road_grade".equals(invalid.getMessage()) ? "invalid_road_grade" : "road_range"));
        }
    }
    private void renderPickPathSection() {
        if (centerlinePick.isActive()) {
            int count = centerlinePick.candidateCount(host != null ? host.appState() : null);
            String activeText = count > 0
                ? PlotI18n.tr("plugin.bridge.pick_path_count", count)
                : tr("new_pick_active");
            wrappedStatus(PluginUiColors.STATUS_INFO, activeText);
            wrappedStatus(PluginUiColors.HINT_GRAY, tr("new_pick_hint"));
            if (count > 0) {
                float btnW = equalButtonWidth(2);
                if (primaryButton(PlotI18n.tr("plugin.bridge.pick_path_confirm", count) + "##bridge_pick_confirm", btnW)) {
                    applyCenterlinePickOutcome(centerlinePick.confirmNow(host != null ? host.appState() : null));
                }
                ImGui.sameLine();
                if (ImGui.button(tr("new_pick_cancel") + "##bridge_pick_cancel", btnW, 0f)) {
                    cancelCenterlinePick();
                }
            } else if (ImGui.button(tr("new_pick_cancel") + "##bridge_pick_cancel", ImGui.getContentRegionAvailX(), 0f)) {
                cancelCenterlinePick();
            }
            return;
        }
        boolean pickDisabled = dirty || deleting;
        if (pickDisabled) ImGui.beginDisabled();
        if (primaryButton(tr("pick_path") + "##bridge_pick_path", ImGui.getContentRegionAvailX())) {
            beginNewBridgeFromCanvas();
        }
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            UIUtils.setTooltip(pickDisabled ? tr("tip_manage_dirty") : tr("new_pick_tooltip"));
        }
        if (pickDisabled) ImGui.endDisabled();
    }

    private void applyPathEdit(BridgePathEditor.Edit pathEdit) {
        if (pathEdit.reversed() && profile != null) {
            try {
                int start = new java.math.BigDecimal(dimensions[0].get().strip()).intValueExact();
                var flipped = profile.reversed(start);
                dimensions[0].set(fmt2(profile.endY()));
                profile = flipped;
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                error = "number_error";
                return;
            }
        }
        if (pathEdit.reversed() && spans != null) spans = spans.reversed();
        var next = pathEdit.alignment();
        pathShape = next.shape();
        coords[0].set(fmt2(next.x1()));
        coords[1].set(fmt2(next.z1()));
        coords[2].set(fmt2(next.x2()));
        coords[3].set(fmt2(next.z2()));
        if (pathEdit.reversed()) {
            approachPlacement = switch (approachPlacement) {
                case START -> ApproachPlacement.END;
                case END -> ApproachPlacement.START;
                default -> approachPlacement;
            };
            abutPlacement = switch (abutPlacement) {
                case START -> AbutmentPlacement.END;
                case END -> AbutmentPlacement.START;
                default -> abutPlacement;
            };
            if (cross.value() != null) cross.load(cross.value().reversed());
        }
        dirty = true;
        error = null;
        invalidateDraftCache();
    }

    private void path() {
        PluginSectionCard.render("bridge.path_pick", tr("card_pick_path"), null,
            PluginSectionCard.SectionTone.LEVEL_0, true, this::renderPickPathSection);
        PluginSectionCard.render("bridge.project_list", tr("card_bridge_list"),
            session.project().bridges().isEmpty() ? null : Integer.toString(session.project().bridges().size()),
            PluginSectionCard.SectionTone.NEUTRAL, true, this::renderBridgeListCard);
        if (!dirty) {
            PluginSectionCard.render("bridge.road_import", tr("card_road_import"), null,
                PluginSectionCard.SectionTone.NEUTRAL,
                (selected != null && selected.source() != null) || runtime.selectedRoad() != null,
                this::roadImport);
        }
        if (!hasDesign()) return;
        PluginSectionCard.render("bridge.alignment", tr("card_alignment"),
            "Y=" + dimensions[0].get().strip(),
            PluginSectionCard.SectionTone.LEVEL_1, true, () -> {
                pathEditor.renderButton(this::draftAlignment, () -> {
                    Design v = draftView();
                    return v != null ? v.section().width() : (selected != null ? selected.section().width() : 7.0);
                });
                // Planar X/Z only while a canvas path anchor (S / V / E) is selected.
                int selectedAnchor = selected != null
                    ? canvasInteraction.selectedAnchorIndex(selected.id()) : -1;
                if (selectedAnchor >= 0) {
                    wrappedStatus(PluginUiColors.HINT_GRAY, tr("coordinates"));
                    float halfW = Math.max(60f, (ImGui.getContentRegionAvailX() - 60f) * 0.5f);
                    ImGui.setNextItemWidth(halfW);
                    dirty |= ImGui.inputText("X1", coords[0]);
                    ImGui.sameLine();
                    ImGui.setNextItemWidth(halfW);
                    dirty |= ImGui.inputText("Z1", coords[1]);
                    ImGui.setNextItemWidth(halfW);
                    dirty |= ImGui.inputText("X2", coords[2]);
                    ImGui.sameLine();
                    ImGui.setNextItemWidth(halfW);
                    dirty |= ImGui.inputText("Z2", coords[3]);
                }
                dimension("elevation", 0);
                if (ImGui.button(tr("auto_fit_elevation"))) {
                    Design fitTarget = draftView();
                    if (fitTarget != null && fitTarget.alignment() != null) {
                        try {
                            var auto = runtime.autoFitElevation(fitTarget);
                            dimensions[0].set(fmt2(auto.elevation()));
                            profile = auto.profile();
                            dirty = true;
                            error = null;
                        } catch (RuntimeException failure) {
                            error = BridgeRuntime.diagnostic(failure);
                        }
                    } else {
                        error = "path_required";
                    }
                }
                if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_auto_fit_elevation"));
                boolean canEditProfile = !structure.straightLevelOnly() || profile != null;
                nextAction("edit_profile");
                ImGui.beginDisabled(!canEditProfile);
                if (ImGui.button(tr("edit_profile"))) {
                    profileEditor.requestOpen();
                }
                ImGui.endDisabled();
                if (!canEditProfile && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    UIUtils.setTooltip(tr("tip_profile_flat_only"));
                }
                length();
            });
        if (dirty) deleting = false;
    }

    private void integer(String key, ImInt value, int min, int max) {
        ImGui.setNextItemWidth(Math.max(78, ImGui.getContentRegionAvailX() * .46f));
        if (ImGui.inputInt(tr(key), value, 1, 5)) {
            value.set(Math.clamp(value.get(), min, max));
            dirty = true;
            invalidateDraftCache();
        }
    }

    // Keep legacy decimal values editable without rounding them on selection.
    private void dimension(String key, int index) {
        ImString field = dimensions[index];
        int min = index == 2 || index == 3 ? 1 : -30_000_000;
        int max = index == 2 ? BridgeProject.MAX_WIDTH : index == 3 ? 256 : 30_000_000;
        try {
            double v = number(field);
            if (v == (int) v) {
                ImInt input = new ImInt((int) v);
                ImGui.setNextItemWidth(Math.max(78, ImGui.getContentRegionAvailX() * .46f));
                if (ImGui.inputInt(tr(key), input, 1, 5)) {
                    field.set(Integer.toString(Math.clamp(input.get(), min, max)));
                    dirty = true;
                    invalidateDraftCache();
                }
                return;
            }
        } catch (NumberFormatException incomplete) {
            // Continue editing the original text.
        }
        if (ImGui.inputText(tr(key), field)) {
            dirty = true;
            invalidateDraftCache();
        }
    }

    private void diagnose(Design view) {
        var input = new GeometryInput(view.alignment(), view.elevation(), view.section(), view.profile(), view.spans());
        if (!input.equals(checked)) {
            checked = input;
            geometryIssue = null;
            cachedLayout = null;
            try {
                cachedLayout = BridgePlanner.prepare(view);
            } catch (IllegalArgumentException e) {
                geometryIssue = BridgeRuntime.diagnostic(e);
            }
        }
        if (geometryIssue != null) BridgeUi.wrap(tr(geometryIssue));
    }

    private void pierControls() {
        dirty |= ImGui.checkbox(tr("enable_piers"), piers);
        if (!piers.get()) return;
        if (spans != null && !spans.marks().isEmpty()) {
            ImGui.textUnformatted(tr("span_edit") + " · " + (spans.marks().size() - 1));
        } else {
            dirty |= ImGui.checkbox(tr("auto_spans"), automatic);
            if (automatic.get()) integer("preferred", preferred, 1, 65536);
            else integer("manual_spans", manual, 1, 4096);
        }
        if (BridgeUi.labeledBeginCombo(tr("pier_type"), "br_pier_type", tr(pierType.name()))) {
            for (Pier type : Pier.values()) if (ImGui.selectable(tr(type.name()), type == pierType)) {
                if (pierType != type) {
                    pierType = type;
                    pierWidth.set(switch (type) { case SINGLE -> 3; case DOUBLE -> 1; case WALL -> 5; case Y -> 2; });
                    pierDepth.set(2);
                    pierGap.set(4);
                    dirty = true;
                }
            }
            ImGui.endCombo();
        }
        integer("pier_width", pierWidth, 1, 64);
        integer("pier_depth", pierDepth, 1, 32);
        if (pierType == Pier.DOUBLE) integer("pier_spacing", pierGap, 1, 64);
        dirty |= ImGui.checkbox(tr("allow_water"), allowWater);
        BridgeUi.wrap(tr(allowWater.get() ? "water_hint" : "dry_only"));
    }

    private void abutmentControls() {
        dirty |= ImGui.checkbox(tr("enable_abutments"), abutments);
        if (!abutments.get()) return;
        if (BridgeUi.labeledBeginCombo(tr("abutment_placement"), "br_abut_place", tr(abutPlacement.name()))) {
            for (AbutmentPlacement p : java.util.List.of(AbutmentPlacement.START, AbutmentPlacement.END,
                AbutmentPlacement.BOTH)) {
                if (ImGui.selectable(tr(p.name()), p == abutPlacement)) {
                    abutPlacement = p;
                    dirty = true;
                }
            }
            ImGui.endCombo();
        }
        if (BridgeUi.labeledBeginCombo(tr("abutment_type"), "br_abut_type", tr(abutType.name()))) {
            for (AbutmentType t : AbutmentType.values()) {
                if (ImGui.selectable(tr(t.name()), t == abutType)) {
                    abutType = t;
                    dirty = true;
                }
            }
            ImGui.endCombo();
        }
        integer("abutment_width", abutWidth, 1, 64);
        integer("abutment_depth", abutDepth, 1, 32);
        if (abutType == AbutmentType.WING_WALL) {
            integer("wing_length", wingLength, 1, 32);
            ImGui.setNextItemWidth(Math.max(78, ImGui.getContentRegionAvailX() * .46f));
            if (ImGui.inputFloat(tr("wing_angle"), wingAngle, 1f, 5f, "%.2f")) {
                wingAngle.set(Math.clamp(wingAngle.get(), 0f, 75f));
                dirty = true;
                invalidateDraftCache();
            }
            integer("wing_thickness", wingThickness, 1, 8);
        } else if (abutType == AbutmentType.STEPPED) {
            integer("step_count", stepCount, 1, 16);
            integer("step_run", stepRun, 1, 16);
            integer("step_rise", stepRise, 1, 16);
        }
        BridgeUi.wrap(tr("abutment_height_auto"));
        if (geometryIssue == null && cachedLayout != null && cachedLayout.abutments() != null) {
            var foot = cachedLayout.abutments();
            int cols = foot.start().size() + foot.end().size();
            if (cols > 0) BridgeUi.wrap(tr("abutment_columns") + " " + cols);
        }
    }

    private void showEndAnalysis(String label, BridgeApproachAnalysis.EndAnalysis end) {
        if (end == null || end.cells().isEmpty()) return;
        BridgeUi.wrap(String.format(Locale.ROOT,
            "%s  Y %d   %s %.2f (%.2f%%)%s   %s %s",
            tr(label), end.targetWalkY(),
            tr("approach_slope"), end.slope(), end.slope() * 100,
            end.steep() ? " (" + tr("approach_steep") + ")" : "",
            tr("approach_ground"), end.hasGround() ? end.groundMin() + "–" + end.groundMax() : "—"));
        if (end.structureOccupied() > 0 || end.terrainFillBlocks() != end.netFillBlocks())
            BridgeUi.wrap(String.format(Locale.ROOT, "  %s %d − %s %d → %s %d",
                tr("approach_terrain_fill"), end.terrainFillBlocks(),
                tr("approach_structure"), end.structureOccupied(),
                tr("approach_fill"), end.netFillBlocks()));
    }

    private void approachControls() {
        dirty |= ImGui.checkbox(tr("enable_approach"), approachOn);
        if (!approachOn.get()) return;
        if (BridgeUi.labeledBeginCombo(tr("approach_placement"), "br_ap_place", tr(approachPlacement.name()))) {
            for (ApproachPlacement p : java.util.List.of(ApproachPlacement.START, ApproachPlacement.END,
                ApproachPlacement.BOTH)) {
                if (ImGui.selectable(tr(p.name()), p == approachPlacement)) {
                    approachPlacement = p;
                    dirty = true;
                }
            }
            ImGui.endCombo();
        }
        integer("approach_length", approachLength, 4, 32);
        if (BridgeUi.labeledBeginCombo(tr("approach_width_mode"), "br_ap_width", tr(approachWidthMode.name()))) {
            for (ApproachWidthMode m : ApproachWidthMode.values()) {
                if (ImGui.selectable(tr(m.name()), m == approachWidthMode)) {
                    approachWidthMode = m;
                    dirty = true;
                }
            }
            ImGui.endCombo();
        }
        if (approachWidthMode != ApproachWidthMode.INHERIT_DECK) integer("approach_width", approachWidth, 1, 1024);
        if (BridgeUi.labeledBeginCombo(tr("approach_target_mode"), "br_ap_target", tr(approachTargetMode.name()))) {
            for (ApproachTargetMode m : ApproachTargetMode.values()) {
                if (ImGui.selectable(tr(m.name()), m == approachTargetMode)) {
                    approachTargetMode = m;
                    dirty = true;
                }
            }
            ImGui.endCombo();
        }
        if (approachTargetMode == ApproachTargetMode.MANUAL) integer("approach_target", approachTargetY, -2048, 2048);
        dirty |= ImGui.checkbox(tr("approach_pave"), approachPave);
        dirty |= ImGui.checkbox(tr("approach_excavate"), approachExcavate);
        if (approachExcavate.get())
            BridgeUi.wrap(tr("approach_excavate_hint"));
        BridgeUi.wrap(tr("approach_hint"));
    }

    private void capControls() {
        if (!piers.get()) {
            BridgeUi.wrap(tr("cap_requires_piers"));
            return;
        }
        integer("cap_width", capWidth, 1, 64);
        integer("cap_depth", capDepth, 1, 32);
        integer("cap_height", capHeight, 1, 16);
        BridgeUi.wrap(tr("cap_dry"));
    }

    /** Shared worldY→screenY frame for deck, abut, and both approaches. */
    record ElevY(int refWalk, float bodyTop, float bodyBot, float yScale) {
        float screen(int worldWalkY) {
            return BridgeApproachAnalysis.screenY(worldWalkY, refWalk, bodyTop, yScale);
        }
    }

    /**
     * Unified L_view scale for theory elevation (bridge length text stays deck-only).
     * {@code eStart}/{@code eEnd} are abutment landward extensions only;
     * {@code approachStart}/{@code approachEnd} are approach lengths beyond those.
     */
    record ElevationLayout(float scale, float bridgePx, float deck0, float deck1,
                           float eStart, float eEnd, float bodyStart, float bodyEnd,
                           float approachStart, float approachEnd) {}

    static ElevationLayout elevationLayout(Design d, float panelW) {
        double length = BridgePath.constructionLength(d.alignment(), d.section().width());
        AbutmentSpec abut = d.section().abutment();
        float eStart = 0, eEnd = 0, bodyStart = 0, bodyEnd = 0;
        if (abut != null && abut.enabled()) {
            float body = abut.depth();
            if (abut.placement() == AbutmentPlacement.START || abut.placement() == AbutmentPlacement.BOTH) {
                eStart = extensionWorld(d, abut, true);
                bodyStart = body;
            }
            if (abut.placement() == AbutmentPlacement.END || abut.placement() == AbutmentPlacement.BOTH) {
                eEnd = extensionWorld(d, abut, false);
                bodyEnd = body;
            }
        }
        float approachStart = 0, approachEnd = 0;
        var approach = d.section().approach();
        if (approach != null && approach.enabled()) {
            float len = approach.length();
            if (approach.placement() == ApproachPlacement.START || approach.placement() == ApproachPlacement.BOTH)
                approachStart = len;
            if (approach.placement() == ApproachPlacement.END || approach.placement() == ApproachPlacement.BOTH)
                approachEnd = len;
        }
        // Shared deck-end origin: L_view uses max(abut extension, approach), not sum.
        float padStart = Math.max(eStart, approachStart), padEnd = Math.max(eEnd, approachEnd);
        float lView = (float) (length + padStart + padEnd);
        float scale = panelW / Math.max(1e-3f, lView);
        float deck0 = padStart * scale;
        float bridgePx = (float) length * scale;
        return new ElevationLayout(scale, bridgePx, deck0, deck0 + bridgePx, eStart, eEnd,
            bodyStart, bodyEnd, approachStart, approachEnd);
    }

    /**
     * Theory step tops (pixels below body top). Uses fixed {@link #REF_ABUT_HEIGHT} so rise is not
     * cancelled; last step still has positive height within the span.
     */
    static float[] stepElevationTops(int count, int rise, float refH, float spanPx) {
        if (count < 1 || rise < 1 || !(refH > 0) || !(spanPx > 0)) return new float[0];
        float yScale = spanPx / refH;
        float[] tops = new float[count];
        for (int i = 1; i <= count; i++) tops[i - 1] = i * rise * yScale;
        return tops;
    }

    /** Landward abutment extension along path (WingGeom corner projection for wings). */
    static float extensionWorld(Design d, AbutmentSpec abut, boolean userStart) {
        if (abut.type() == AbutmentType.STEPPED && abut.step() != null)
            return abut.step().count() * abut.step().run();
        if (abut.type() == AbutmentType.WING_WALL && abut.wing() != null) {
            Alignment a = d.alignment();
            boolean swap = a.x1() > a.x2() || (a.x1() == a.x2() && a.z1() > a.z2());
            boolean atNorm = userStart != swap;
            return (float) BridgeAbutments.wingLandwardReach(d, atNorm, abut.wing());
        }
        return 0;
    }

    private static String trOrRaw(String key) {
        String t = PlotI18n.tr("plugin.bridge." + key);
        return t == null || t.isBlank() || t.equals("plugin.bridge." + key) ? key : t;
    }

    /**
     * Worst excavation verdict per station for one approach end.
     * Filters columns to that end's cells before stationIndex (no cross-end pollution).
     */
    static Map<Integer, BridgeApproachExcavation.Verdict> excavationVerdictByStation(
            BridgeApproachAnalysis.Result analysis, boolean start, Design d, int length) {
        var out = new HashMap<Integer, BridgeApproachExcavation.Verdict>();
        if (analysis == null || analysis.excavation() == null || analysis.excavation().columns().isEmpty())
            return out;
        var end = start ? analysis.start() : analysis.end();
        if (end == null || end.cells().isEmpty()) return out;
        Set<Cell> endCells = end.cells();
        for (var col : analysis.excavation().columns()) {
            if (!endCells.contains(col.cell())) continue;
            int st = BridgeApproachAnalysis.stationIndex(col.cell(), d, start, length);
            var v = col.verdict();
            var prev = out.get(st);
            if (prev == null || verdictRank(v) > verdictRank(prev)) out.put(st, v);
        }
        return out;
    }

    /** Cut band color from excavation verdict (fallback = legacy muted cut). */
    static int elevCutColor(BridgeApproachExcavation.Verdict worst, int fallback) {
        if (worst == null) return fallback;
        return switch (worst) {
            case SAFE -> 0xff3e5a6b;
            case OVER_DEPTH -> 0xff2a2a9a;
            case UNSAFE -> 0xff2a4cff;
            case STRUCTURE_CONFLICT -> 0xff4a2a8a;
        };
    }

    /** Screen-space band kind: fill when gTop &gt; top, cut when gTop &lt; top. */
    static int elevBandKind(float gTop, float top) {
        if (gTop > top) return 1; // fill
        if (gTop < top) return -1; // cut
        return 0;
    }

    private static int verdictRank(BridgeApproachExcavation.Verdict v) {
        return switch (v) {
            case SAFE -> 1;
            case OVER_DEPTH -> 2;
            case STRUCTURE_CONFLICT -> 3;
            case UNSAFE -> 4;
        };
    }

    private void design() {
        if (!hasDesign()) return;
        Design liveView = draftView();
        Section currentSection = liveView != null ? liveView.section() : selected.section();
        String matchedPresetId = BridgePresetBrowserPanel.matchPresetId(currentSection);

        PluginSectionCard.render("bridge.preset_card", tr("card_preset_structure"), tr(matchedPresetId),
            PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                // 实时 3D 轨道体素预览 + 独立预设浏览器入口
                orbitPreview.render("design_3d_preview", currentSection, ImGui.getContentRegionAvailX(), 156f);
                String matchedId = matchedPresetId;
                wrappedStatus(PluginUiColors.HINT_GRAY, tr("current_preset_label") + ": " + tr(matchedId));
                if (ImGui.button(tr(presetBrowser.isOpen() ? "close_preset_browser" : "open_preset_browser"),
                        ImGui.getContentRegionAvailX(), 0)) {
                    if (presetBrowser.isOpen()) presetBrowser.close();
                    else presetBrowser.openFor(currentSection);
                }
                if (!savingCustomPreset) {
                    if (ImGui.button(tr("preset_save_custom"), ImGui.getContentRegionAvailX(), 0)) {
                        savingCustomPreset = true;
                        customPresetName.set(name.get().isBlank() ? tr("default_name") : name.get());
                        customPresetNotice = null;
                    }
                } else {
                    ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
                    ImGui.inputTextWithHint("##custom_preset_name", tr("preset_custom_name_hint"), customPresetName);
                    if (ImGui.button(tr("apply") + "##save_custom_ok")) {
                        try {
                            if (presetBrowser.customPresets().isLoadCorrupt()) {
                                customPresetNotice = tr("custom_presets_corrupt");
                            } else {
                                presetBrowser.customPresets().save(customPresetName.get(), currentSection);
                                savingCustomPreset = false;
                                customPresetNotice = tr("preset_custom_saved");
                            }
                        } catch (Exception ex) {
                            customPresetNotice = "custom_presets_corrupt".equals(ex.getMessage())
                                ? tr("custom_presets_corrupt") : tr("save_error");
                        }
                    }
                    ImGui.sameLine();
                    if (ImGui.button(tr("cancel") + "##save_custom_cancel")) {
                        savingCustomPreset = false;
                    }
                }
                if (customPresetNotice != null) {
                    boolean noticeOk = customPresetNotice.equals(tr("preset_custom_saved"));
                    wrappedStatus(noticeOk ? PluginUiColors.STATUS_OK : PluginUiColors.ERROR, customPresetNotice);
                }
                // Bridge type comes only from the preset browser / “reset to full preset”;
                // a separate structure combo duplicated that and could overwrite a specific preset.
                ImGui.spacing();
                Design fitView = draftView();
                if (BridgePathFit.applicable(fitView) && ImGui.button(tr("fit_path"))) {
                    try {
                        choose(BridgePathFit.fit(fitView), true);
                    } catch (IllegalArgumentException invalid) {
                        error = BridgeRuntime.diagnostic(invalid);
                    }
                }
                if (BridgePathFit.applicable(fitView)) ImGui.sameLine();
                if (ImGui.button(tr("reset_section"))) {
                    for (var id : List.of(BridgeProject.SLAB, BridgeProject.BOX, BridgeProject.TWIN, BridgeProject.STONE_ARCH, BridgeProject.STRAIGHT_FRAME, BridgeProject.WARREN, BridgeProject.STAY_PRESETS.getFirst(), BridgeProject.SUSPENSION_PRESETS.getFirst(), BridgeProject.TRESTLE_PRESETS.getFirst())) {
                        Section preset = BridgeProject.PRESETS.get(id);
                        if (preset.structure() == structure) {
                            if (hasCustomOverrides()) {
                                pendingResetSection = preset;
                                pendingResetPromptKey = "confirm_reset_section";
                            } else {
                                choose(preset, true);
                            }
                        }
                    }
                }
                if (pendingResetSection != null) {
                    wrappedStatus(PluginUiColors.WARNING, tr(pendingResetPromptKey));
                    if (ImGui.button(tr("confirm_continue") + "##reset_ok")) {
                        Section target = pendingResetSection;
                        pendingResetSection = null;
                        pendingResetPromptKey = null;
                        choose(target, true);
                    }
                    nextAction("cancel");
                    if (ImGui.button(tr("cancel") + "##reset_cancel")) {
                        pendingResetSection = null;
                        pendingResetPromptKey = null;
                    }
                }
            });
        String deckSummary = tr("width") + " " + (cross.value() != null ? fmt2(cross.value().width()) : dimensions[2].get().strip())
            + " · " + tr("thickness") + " " + dimensions[3].get().strip();
        PluginSectionCard.render("bridge.deck", tr("deck_group"), deckSummary,
            PluginSectionCard.SectionTone.LEVEL_1, true, () -> {
                if (cross.value() == null) dimension("width", 2);
                else ImGui.textUnformatted(tr("width") + " " + fmt2(cross.value().width()));

                dimension("thickness", 3);
                spanEditor.renderButton(this::draftView);
            });
        Design view = draftView();
        if (view == null) {
            try { edited(); }
            catch (NumberFormatException invalid) { wrappedStatus(PluginUiColors.ERROR, tr("number_error")); }
            catch (IllegalArgumentException invalid) { wrappedStatus(PluginUiColors.ERROR, tr(BridgeRuntime.validationDiagnostic(invalid))); }
            catch (ArithmeticException invalid) { wrappedStatus(PluginUiColors.ERROR, tr("invalid_revision")); }
            return;
        }
        Section s = view.section();
        diagnose(view);
        if (geometryIssue == null || view.alignment() == null || view.alignment().shape() == null) {
            PluginSectionCard.render("bridge.elevation_card", tr("card_elevation_view"), null,
                PluginSectionCard.SectionTone.NEUTRAL, true, () -> {
                    boolean canEditProfile = !structure.straightLevelOnly() || profile != null;
                    schematic.renderElevation(view, runtime, geometryIssue, canEditProfile, profileEditor::requestOpen);
                });
        }
        PluginSectionCard.render("bridge.section_card", tr("card_section_view"), null,
            PluginSectionCard.SectionTone.NEUTRAL, true, () -> {
                String label = tr("width") + " " + fmt2(s.width());
                if (s.girderHeight() > 0) label += "   " + tr("girder_height") + " " + s.girderHeight();
                if (s.twin() != null) label += "   " + tr("clear_gap") + " " + (s.twin().spacing() - s.twin().flange());
                if (s.box() != null && s.box().hollow())
                    label += "   " + tr("clear_gap") + " " + (s.box().width() - 2 * s.box().wall());
                BridgeUi.wrap(label);
                float available = Math.max(10, ImGui.getContentRegionAvailX() - 8);
                boolean showMid = BridgeSupports.active(view) && geometryIssue == null;
                boolean showHead = BridgeAbutments.active(view) && geometryIssue == null;
                if (showMid && showHead) {
                    boolean paired = pairSections(available, ImGui.getFontSize(), Math.max(
                        ImGui.calcTextSize(tr("section_midspan")).x, ImGui.calcTextSize(tr("section_bridgehead")).x));
                    float halfW = paired ? (available - 8) / 2 : available;
                    ImGui.beginGroup();
                    ImGui.textUnformatted(tr("section_midspan"));
                    schematic.renderCrossSection(view, s, halfW, true, false);
                    ImGui.endGroup();
                    if (paired) ImGui.sameLine(0, 8);
                    ImGui.beginGroup();
                    ImGui.textUnformatted(tr("section_bridgehead"));
                    schematic.renderCrossSection(view, s, halfW, false, true);
                    ImGui.endGroup();
                } else if (showMid) {
                    ImGui.textUnformatted(tr("section_midspan"));
                    schematic.renderCrossSection(view, s, available, true, false);
                } else if (showHead) {
                    ImGui.textUnformatted(tr("section_bridgehead"));
                    schematic.renderCrossSection(view, s, available, false, true);
                } else {
                    schematic.renderCrossSection(view, s, available, false, false);
                }
                ImGui.textUnformatted(tr("total_depth") + " " + fmt2(s.thickness() + s.girderHeight()));
            });
    }

    // Keep material inputs visible while the user types a partial block ID.
    private boolean usesPiers() {
        if (!piers.get()) return false;
        if (spans != null && spans.marks().size() > 2) return true;
        if (!automatic.get()) return manual.get() > 1;
        try {
            Alignment a = draftAlignment();
            if (a == null) return false;
            double width = cross.value() != null ? cross.value().width() : number(dimensions[2]);
            double length = a.shape() != null
                ? BridgePath.constructionLength(a, width)
                : a.length();
            return preferred.get() > 0 && Math.round(length / preferred.get()) > 1;
        } catch (IllegalArgumentException incomplete) {
            return false;
        }
    }

    private boolean hasCustomOverrides() {
        return dirty || cross.value() != null || profile != null || spans != null;
    }

    private void componentControls() {
        if (structure == Structure.TRESTLE) {
            PluginSectionCard.render("bridge.structure_params", tr(structure.name()),
                tr("brace_" + brace.name()) + " · H" + bentHeight.get(),
                PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                    integer("bent_height", bentHeight, 2, 64);
                    integer("transom_depth", transomDepth, 1, 16);
                    if (BridgeUi.labeledBeginCombo(tr("BRACE"), "br_brace", tr("brace_" + brace.name()))) {
                        for (var mode : BridgeTrestle.Brace.values())
                            if (ImGui.selectable(tr("brace_" + mode.name()), mode == brace)) {
                                brace = mode;
                                dirty = true;
                            }
                        ImGui.endCombo();
                    }
                });
        } else if (structure == Structure.SUSPENSION) {
            PluginSectionCard.render("bridge.structure_params", tr(structure.name()),
                "H" + towerHeight.get() + " · sag " + sag.get(),
                PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                    integer("tower_height", towerHeight, 4, 256);
                    integer("sag", sag, 1, 128);
                    integer("hanger_spacing", hangerSpacing, 2, 64);
                    integer("anchor_height", anchorHeight, 1, 64);
                    integer("anchor_width", anchorWidth, 1, 64);
                    integer("anchor_depth", anchorDepth, 1, 64);
                });
        } else if (structure == Structure.STAYED) {
            PluginSectionCard.render("bridge.structure_params", tr(structure.name()),
                tr("tower_" + stayTower.name()) + " · H" + towerHeight.get(),
                PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                    if (BridgeUi.labeledBeginCombo(tr("stay_tower"), "br_stay_tower", tr("tower_" + stayTower.name()))) {
                        for (var tower : BridgeStay.Tower.values())
                            if (ImGui.selectable(tr("tower_" + tower.name()), tower == stayTower)) {
                                stayTower = tower;
                                dirty = true;
                            }
                        ImGui.endCombo();
                    }
                    integer("tower_height", towerHeight, 4, 256);
                    integer("stay_count", stayCount, 1, 32);
                    if (BridgeUi.labeledBeginCombo(tr("stay_pattern"), "br_stay_pat", tr("stay_" + stayPattern.name()))) {
                        for (var style : BridgeStay.Pattern.values())
                            if (ImGui.selectable(tr("stay_" + style.name()), style == stayPattern)) {
                                stayPattern = style;
                                dirty = true;
                            }
                        ImGui.endCombo();
                    }
                });
        } else if (structure == Structure.TRUSS) {
            PluginSectionCard.render("bridge.structure_params", tr(structure.name()),
                tr(trussPattern.name()) + " · H" + trussHeight.get(),
                PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                    if (BridgeUi.labeledBeginCombo(tr("web_type"), "br_truss_web", tr(trussPattern.name()))) {
                        for (var kind : BridgeTruss.Pattern.values()) if (ImGui.selectable(tr(kind.name()), trussPattern == kind)) {
                            trussPattern = kind;
                            dirty = true;
                        }
                        ImGui.endCombo();
                    }
                    if (BridgeUi.labeledBeginCombo(tr("truss_position"), "br_truss_pos", tr("truss_" + trussPosition.name()))) {
                        for (var type : BridgeTruss.Placement.values())
                            if (ImGui.selectable(tr("truss_" + type.name()), trussPosition == type)) {
                                trussPosition = type;
                                dirty = true;
                            }
                        ImGui.endCombo();
                    }
                    integer("truss_height", trussHeight, 2, 64);
                    integer("truss_panels", panels, 2, 64);
                    integer("chord_width", chordWidth, 1, 16);
                    integer("web_width", webWidth, 1, 16);
                    dirty |= ImGui.checkbox(tr("overhead"), overhead);
                });
        } else if (structure == Structure.FRAME) {
            PluginSectionCard.render("bridge.structure_params", tr(structure.name()),
                tr("leg_" + frameKind.name()) + " · H" + legHeight.get(),
                PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                    BridgeUi.wrap(tr("frame_hint"));
                    if (BridgeUi.labeledBeginCombo(tr("leg_shape"), "br_leg_shape", tr("leg_" + frameKind.name()))) {
                        for (var kind : BridgeFrame.Kind.values()) if (ImGui.selectable(tr("leg_" + kind.name()), frameKind == kind)) {
                            frameKind = kind;
                            if (kind != BridgeFrame.Kind.STRAIGHT && spread.get() == 0) spread.set(6);
                            dirty = true;
                        }
                        ImGui.endCombo();
                    }
                    integer("frame_min", frameMin, 1, 64);
                    integer("frame_max", frameMax, 1, 128);
                    integer("frame_transition", transition, 1, 128);
                    integer("leg_height", legHeight, 2, 128);
                    integer("leg_width", legWidth, 1, 32);
                    integer("leg_depth", legDepth, 1, 32);
                    if (frameKind != BridgeFrame.Kind.STRAIGHT) integer("leg_spread", spread, 0, 128);
                });
        } else if (structure == Structure.ARCH) {
            PluginSectionCard.render("bridge.structure_params", tr(structure.name()),
                tr(archShape.name()) + " · R" + rise.get(),
                PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                    if (BridgeUi.labeledBeginCombo(tr("arch_shape"), "br_arch_shape", tr(archShape.name()))) {
                        for (var shape : BridgeArch.Shape.values()) if (ImGui.selectable(tr(shape.name()), shape == archShape)) {
                            archShape = shape;
                            dirty = true;
                        }
                        ImGui.endCombo();
                    }
                    if (BridgeUi.labeledBeginCombo(tr("arch_web"), "br_arch_web", tr(archWeb.name()))) {
                        for (var webType : BridgeArch.Web.values()) if (ImGui.selectable(tr(webType.name()), webType == archWeb)) {
                            archWeb = webType;
                            dirty = true;
                        }
                        ImGui.endCombo();
                    }
                    integer("arch_rise", rise, 2, 128);
                    integer("arch_thickness", archThickness, 1, 32);
                    integer("rib_width", ribWidth, 1, 32);
                    dirty |= ImGui.checkbox(tr("paired_ribs"), paired);
                    if (archWeb != BridgeArch.Web.SOLID) integer("arch_spacing", archSpacing, 2, 64);
                });
        } else if (structure != Structure.BEAM_SLAB) {
            PluginSectionCard.render("bridge.girder", tr("MAIN_GIRDER"),
                "H" + height.get(),
                PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                    integer("girder_height", height, 1, 256);
                    if (structure == Structure.BEAM_BOX) {
                        integer("box_width", boxWidth, 1, 1024);
                        dirty |= ImGui.checkbox(tr("hollow"), hollow);
                        if (hollow.get()) integer("wall", wall, 1, 128);
                    } else {
                        integer("spacing", spacing, 2, 1024);
                        integer("web", web, 1, 128);
                        integer("flange", flange, 1, 128);
                    }
                });
        }
        if (!structure.straightLevelOnly()) {
            String coverSummary = covered.get() ? "H" + coverHeight.get() : null;
            PluginSectionCard.render("bridge.cover_card", tr("cover"), coverSummary,
                PluginSectionCard.SectionTone.NEUTRAL, false, () -> {
                    dirty |= ImGui.checkbox(tr("cover"), covered);
                    if (covered.get()) {
                        dirty |= ImGui.checkbox(tr("gabled"), gabled);
                        dirty |= ImGui.checkbox(tr("cover_walls"), walls);
                        integer("cover_height", coverHeight, 2, 64);
                        integer("cover_spacing", coverSpacing, 2, 64);
                        if (gabled.get()) integer("cover_pitch", coverPitch, 1, 32);
                        long coverTok = selectionToken;
                        dirty |= BridgeMaterialRow.render("cover_post", tr("COVER_POST"), postState,
                            () -> disposed || coverTok != selectionToken, () -> { dirty = true; runtime.invalidate(); });
                        dirty |= BridgeMaterialRow.render("cover_roof", tr("ROOF"), roofState,
                            () -> disposed || coverTok != selectionToken, () -> { dirty = true; runtime.invalidate(); });
                    }
                });
        }
        String pierSummary = piers.get() ? tr(pierType.name()) : null;
        PluginSectionCard.render("bridge.support", tr("supports"), pierSummary,
            PluginSectionCard.SectionTone.NEUTRAL, false, this::pierControls);
        if (piers.get()) {
            String capSummary = capWidth.get() + "×" + capDepth.get() + "×" + capHeight.get();
            PluginSectionCard.render("bridge.cap", tr("cap_group"), capSummary,
                PluginSectionCard.SectionTone.NEUTRAL, false, this::capControls);
        }
        String abutSummary = abutments.get() ? tr(abutPlacement.name()) + " · " + tr(abutType.name()) : null;
        PluginSectionCard.render("bridge.abutment", tr("abutments"), abutSummary,
            PluginSectionCard.SectionTone.NEUTRAL, false, this::abutmentControls);
        if (approachOn.get() || structure != Structure.TRESTLE && (structure != Structure.ARCH || archWeb != BridgeArch.Web.HANGERS)) {
            String approachSummary = approachOn.get() ? tr(approachPlacement.name()) + " · L" + approachLength.get() : null;
            PluginSectionCard.render("bridge.approach", tr("approach_group"), approachSummary,
                PluginSectionCard.SectionTone.NEUTRAL, false, this::approachControls);
        }
    }

    private void components() {
        if (!hasDesign()) return;
        String crossSummary = cross.value() != null
            ? tr("cross_" + cross.value().use()) + " / " + cross.value().bands().size()
            : null;
        PluginSectionCard.render("bridge.cross_section_card", tr("cross_editor"), crossSummary,
            PluginSectionCard.SectionTone.LEVEL_1, true, () -> cross.renderButton(dimensions[2], materials.get(Role.DECK_SURFACE).get()));
        componentControls();
        int decorCount = (decorSmoothGrade.get() ? 1 : 0) + (decorPierFooting.get() ? 1 : 0) + (decorPortalLights.get() ? 1 : 0);
        String decorSummary = decorCount > 0 ? decorCount + "/3" : null;
        PluginSectionCard.render("bridge.decor_card", tr("card_decor"), decorSummary,
            PluginSectionCard.SectionTone.NEUTRAL, false, () -> {
                dirty |= ImGui.checkbox(tr("decor_smooth_grade"), decorSmoothGrade);
                if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_decor_smooth_grade"));
                dirty |= ImGui.checkbox(tr("decor_pier_footing"), decorPierFooting);
                if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_decor_pier_footing"));
                dirty |= ImGui.checkbox(tr("decor_portal_lights"), decorPortalLights);
                if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_decor_portal_lights"));
                if (decorPortalLights.get()) {
                    long tokDecor = selectionToken;
                    dirty |= BridgeMaterialRow.render("decor_lamp", tr("lamp_material"), decorLightState,
                        () -> disposed || tokDecor != selectionToken, () -> { dirty = true; runtime.invalidate(); });
                }
            });
        int matCount = structure.roles().size() + (usesPiers() ? 2 : 0) + (abutments.get() ? 1 : 0) + (approachOn.get() ? 2 : 0);
        PluginSectionCard.render("bridge.materials", tr("materials"), Integer.toString(matCount),
            PluginSectionCard.SectionTone.NEUTRAL, false, this::materialControls);
    }

    /** Apply theme materials only; keep pier/abutment/approach geometry draft fields. */
    private void applyMaterialTheme(Section themed) {
        if (themed == null) return;
        structure = themed.structure();
        materials.keySet().retainAll(structure.roles());
        for (Role role : structure.roles()) {
            String value = themed.materials().get(role);
            if (value == null) continue;
            ImString field = materials.get(role);
            if (field == null) {
                field = new ImString(Math.max(512, value.length() + 1));
                materials.put(role, field);
            }
            field.set(value);
        }
        var spec = themed.support();
        if (spec != null) {
            capState.set(spec.capMaterial());
            pierState.set(spec.pierMaterial());
        }
        var abut = themed.abutment();
        if (abut != null && abut.material() != null) abutState.set(abut.material());
        var ap = themed.approach();
        if (ap != null) {
            if (ap.surfaceMaterial() != null && !ap.surfaceMaterial().isBlank()) {
                approachSurfaceState.set(ap.surfaceMaterial());
            }
            if (ap.fillMaterial() != null && !ap.fillMaterial().isBlank()) {
                approachFillState.set(ap.fillMaterial());
            }
        }
        if (themed.crossSection() != null) cross.load(themed.crossSection());
        if (themed.cover() != null) {
            roofState.set(themed.cover().roof());
            postState.set(themed.cover().post());
        }
        if (themed.decor() != null && themed.decor().lightMaterial() != null
                && !themed.decor().lightMaterial().isBlank()) {
            decorLightState.set(themed.decor().lightMaterial());
        }
    }

    private void materialControls() {
        // One-click material theme (materials only; keep draft geometry).
        if (BridgeUi.labeledBeginCombo(tr("material_theme"), "mat_theme", tr("material_theme_pick"))) {
            for (var theme : BridgeMaterialThemes.ALL) {
                if (ImGui.selectable(tr("theme_" + theme.id()) + "##" + theme.id(), false)) {
                    Design view = draftView();
                    Section base = view != null ? view.section() : (selected != null ? selected.section() : null);
                    if (base != null) {
                        Section themed = BridgeMaterialThemes.apply(base, theme);
                        selectionToken++;
                        applyMaterialTheme(themed);
                        dirty = true;
                        runtime.invalidate();
                        invalidateDraftCache();
                    } else {
                        error = "material_theme_no_design";
                    }
                }
            }
            ImGui.endCombo();
        }
        if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_material_theme"));
        ImGui.separator();
        var roles = new java.util.ArrayList<>(structure.roles());
        if (usesPiers()) {
            roles.add(Role.PIER_CAP);
            roles.add(Role.PIER);
        }
        if (abutments.get()) roles.add(Role.ABUTMENT_BODY);
        if (approachOn.get()) {
            roles.add(Role.APPROACH_SURFACE);
            roles.add(Role.APPROACH_FILL);
        }
        long token = selectionToken;
        for (Role role : roles) {
            ImString field = role == Role.PIER ? pierState
                : role == Role.PIER_CAP ? capState
                : role == Role.ABUTMENT_BODY ? abutState
                : role == Role.APPROACH_SURFACE ? approachSurfaceState
                : role == Role.APPROACH_FILL ? approachFillState
                : materials.get(role);
            dirty |= BridgeMaterialRow.render(role.name(), tr(role.name()), field,
                () -> disposed || token != selectionToken,
                () -> { dirty = true; runtime.invalidate(); });
            ImGui.separator();
        }
        wrappedStatus(PluginUiColors.HINT_GRAY, tr("materials_hint"));
    }

    private static boolean primaryButton(String label, float width) {
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.ACCENT_BLUE);
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.ButtonHovered, PluginUiColors.INFO_BLUE);
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.ButtonActive, PluginUiColors.STATUS_INFO);
        try {
            return width > 0f ? ImGui.button(label, width, 0f) : ImGui.button(label);
        } finally {
            ImGui.popStyleColor(3);
        }
    }

    private void length() {
        Design view = draftView();
        if (view == null || view.alignment() == null) {
            BridgeUi.wrap(tr("PATH_REQUIRED"));
            return;
        }
        Alignment a = view.alignment();
        if (a.shape() != null) {
            try {
                var path = BridgePath.construction(a, view.section().width());
                BridgeUi.wrap(String.format(Locale.ROOT, "%s %.2f", tr("length"), path.length()));
            } catch (IllegalArgumentException invalid) {
                BridgeUi.wrap(tr(BridgeRuntime.diagnostic(invalid)));
            }
            return;
        }
        BridgeUi.wrap(String.format(Locale.ROOT, "%s %.2f   %.2f°", tr("length"), a.length(),
            Math.toDegrees(Math.atan2(a.z2() - a.z1(), a.x2() - a.x1()))));
        BridgeUi.wrap(String.format(Locale.ROOT, "(%.2f, %.2f) → (%.2f, %.2f)", a.x1(), a.z1(), a.x2(), a.z2()));
    }

    private void generate() {
        if (!hasDesign()) return;
        Section section = selected.section();
        PluginSectionCard.render("bridge.build_overview", tr("card_build_overview"), tr(section.structure().name()),
            PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
                wrappedStatus(PluginUiColors.STATUS_INFO, tr(section.structure().name()));
                length();
                BridgeUi.wrap(String.format(Locale.ROOT, "%s %.2f   %s %.2f   %s %.2f",
                    tr("elevation"), selected.elevation(), tr("width"), section.width(), tr("thickness"), section.thickness()));
                String readinessWarn = runtime.worldReadinessWarning();
                if (readinessWarn != null && !readinessWarn.isBlank()) {
                    wrappedStatus(PluginUiColors.WARNING, readinessWarn);
                }
            });
        PluginSectionCard.render("bridge.build_actions", tr("card_build_actions"),
            runtime.count() > 0 ? Integer.toString(runtime.count()) : null,
            PluginSectionCard.SectionTone.LEVEL_1, true, () -> generateBody(section));
    }

    private void generateBody(Section section) {
        BridgeBuild task = runtime.task();
        if (task != null && task.running()) {
            var p = task.progress();
            int done = p == null ? 0 : p.success() + p.unchanged() + p.failed();
            int total = p == null ? 0 : p.total();
            PluginJobProgressUi.renderJobProgress(
                tr(task.operation()) + (total > 0 ? "  " + PluginJobProgressUi.formatCounts(done, total) : ""),
                done, total, ImGui.getContentRegionAvailX(), "plugin.bridge.stop", task::cancel);
            if (p != null) counts(p.total(), p.sent(), p.success(), p.unchanged(), p.failed(), p.awaiting());
            return;
        }
        if (task != null && task.result() != null) {
            var r = task.result();
            if (task.journalFailed()) wrappedStatus(PluginUiColors.ERROR, tr("journal_error"));
            boolean replay = !"construction".equals(task.operation());
            String status = resultKey(r, replay, task.orphaned(), task.journalFailed());
            boolean complete = status.equals("finished") || status.equals("already_restored");
            wrappedStatus(complete ? PluginUiColors.STATUS_OK : PluginUiColors.WARNING,
                tr(task.operation()) + " " + tr(status));
            counts(r.total(), r.sent(), r.success(), r.unchanged(), r.failed(), r.unconfirmedIndices().size());
            if (!r.unconfirmedIndices().isEmpty() || task.orphaned()) wrappedStatus(PluginUiColors.WARNING, tr("audit"));
            if (replay && !complete && !r.isFullSuccess()) wrappedStatus(PluginUiColors.WARNING, tr("retry_history"));
            if (task.operation().equals("construction") && r.success() > 0 && !task.orphaned()) {
                wrappedStatus(PluginUiColors.HINT_GRAY, tr("undo_hint"));
                if (runtime.canUndoWorldBuild()
                        && ImGui.button(tr("undo_world_build") + "##gen_undo_world",
                            ImGui.getContentRegionAvailX(), 0f)) {
                    runtime.undoLastWorldBuild();
                }
            }
        }
        if (dirty) {
            wrappedStatus(PluginUiColors.WARNING, tr("generate_dirty_hint"));
            if (primaryButton(tr("apply_and_preview"), ImGui.getContentRegionAvailX())) {
                edit(this::edited);
                if (!dirty && selected != null) runtime.refresh(selected);
            }
            if (ImGui.button(tr("discard") + "##gen_discard", ImGui.getContentRegionAvailX(), 0f)) select(selected);
            return;
        }
        if (section.support() == null && section.spanCount() != 1) {
            BridgeUi.wrap(tr("single"));
            return;
        }
        if (selected.alignment() == null) {
            wrappedStatus(PluginUiColors.WARNING, tr("PATH_REQUIRED"));
            return;
        }
        if (BridgeApproach.active(selected)) {
            if (ImGui.button(tr("approach_read"))) runtime.analyzeApproach(selected);
            var analysis = runtime.approachAnalysis();
            if (analysis != null && !runtime.approachAnalysisCurrent(selected)) {
                BridgeUi.wrap(tr("approach_expired"));
            } else if (analysis != null) {
                if (!analysis.ok()) {
                    String code = analysis.issue() == null ? "approach_fail" : analysis.issue();
                    var cell = analysis.problemCell();
                    BridgeUi.wrap(tr(code) + (cell == null ? ""
                        : "  XZ (" + cell.x() + ", " + cell.z() + ")"));
                } else {
                    showEndAnalysis("START", analysis.start());
                    showEndAnalysis("END", analysis.end());
                    BridgeUi.wrap(String.format(Locale.ROOT,
                        "%s %d (%s %d)   %s %d (%s %d)   %s %d",
                        tr("approach_fill"), analysis.fillBlocks(),
                        tr("approach_fill_cols"), analysis.fillColumns(),
                        tr("approach_cut_est"), analysis.cutBlocks(),
                        tr("approach_cut_cols"), analysis.cutColumns(),
                        tr("approach_conflict"), analysis.abutConflict()));
                    if (analysis.structureOccupied() > 0)
                        BridgeUi.wrap(String.format(Locale.ROOT, "%s %d → %s %d",
                            tr("approach_terrain_fill"), analysis.terrainFillBlocks(),
                            tr("approach_structure"), analysis.structureOccupied()));
                    BridgeUi.wrap(tr("approach_estimate_hint"));
                    if (analysis.cutBlocks() > 0 || analysis.cutColumns() > 0)
                        BridgeUi.wrap(tr("approach_cut_blocks_construct"));
                    var excav = analysis.excavation();
                    if (excav != null && !excav.columns().isEmpty()) {
                        BridgeUi.wrap(String.format(Locale.ROOT, "%s %d   %s %d   %s %d   %s %d   %s %d %s",
                            tr("approach_excav_demand"), excav.demandBlocks(),
                            tr("approach_excav_safe"), excav.safeBlocks(),
                            tr("approach_excav_over"), excav.overDepthBlocks(),
                            tr("approach_excav_unsafe"), excav.unsafeBlocks(),
                            tr("approach_excav_conflict"), excav.conflictColumns(),
                            tr("approach_excav_conflict_cols")));
                        BridgeUi.wrap(tr("approach_excav_legend"));
                        BridgeUi.wrap(tr("approach_excav_analysis_only"));
                        excav.columns().stream()
                            .filter(col -> col.verdict() != BridgeApproachExcavation.Verdict.SAFE)
                            .limit(6)
                            .forEach(col -> BridgeUi.wrap(String.format(Locale.ROOT, "  %s (%d,%d) %s",
                                trOrRaw("verdict_" + col.verdict().name()), col.cell().x(), col.cell().z(),
                                col.reason() == null ? "" : trOrRaw(col.reason()))));
                    }
                    else
                        BridgeUi.wrap(tr("approach_construct_hint"));
                }
            }
        }
        var freeBuildFlag = new ImBoolean(runtime.freeBuild());
        if (ImGui.checkbox(tr("free_build_mode") + "##free_build_mode", freeBuildFlag)) {
            runtime.setFreeBuild(freeBuildFlag.get());
        }
        if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_free_build_mode"));
        if (primaryButton(tr("preview"), ImGui.getContentRegionAvailX())) runtime.refresh(selected);
        if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_preview"));
        if (runtime.count() > 0) {
            if (ImGui.button(tr("clear"), ImGui.getContentRegionAvailX(), 0f)) {
                runtime.invalidate();
                return;
            }
        }
        if (runtime.issue() != null) {
            var cell = runtime.problem();
            String detail = runtime.problemDetail();
            StringBuilder msg = new StringBuilder(tr(runtime.issue()));
            if (cell != null) msg.append("  XZ (").append(cell.x()).append(", ").append(cell.z()).append(')');
            if (detail != null && !detail.isBlank()) msg.append(' ').append(detail);
            wrappedStatus(PluginUiColors.ERROR, msg.toString());
            if ("pier_blocked".equals(runtime.issue())
                    || ("clearance".equals(runtime.issue()) && runtime.canUndoWorldBuild())) {
                BridgeUi.wrap(tr("rebuild_hint"));
            }
            if ("pier_water".equals(runtime.issue()) && selected.section().support() != null
                    && !selected.section().support().allowWater()) {
                if (ImGui.button(tr("allow_water") + "##quick_allow_water")) {
                    allowWater.set(true);
                    edit(this::edited);
                    runtime.refresh(selected);
                }
            }
        } else if (BridgeSupports.active(selected) && runtime.terrain() == null) BridgeUi.wrap(tr("unsampled"));
        for (var warn : runtime.warnings()) {
            wrappedStatus(PluginUiColors.WARNING, tr(warn));
        }
        if (runtime.count() == 0) return;
        var terrain = runtime.terrain();
        var apSummary = terrain == null ? null : terrain.approach();
        int clearsSummary = apSummary == null ? 0 : apSummary.cutBlocks();
        BridgeUi.wrap(tr("count") + " " + runtime.count()
            + (clearsSummary > 0 ? "   (" + tr("solid_targets") + " " + (runtime.count() - clearsSummary) + ")" : ""));
        if (selected.source() == null) {
            if (!runtime.confirming()) {
                if (primaryButton(tr("prepare"), ImGui.getContentRegionAvailX())) runtime.confirm(true);
                if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_prepare"));
            } else {
                wrappedStatus(PluginUiColors.WARNING,
                    String.format(Locale.ROOT, tr("build_confirm_summary"), runtime.count()));
                BridgeUi.wrap(tr("warning"));
                if (primaryButton(tr("construct") + "##confirm_construct", ImGui.getContentRegionAvailX()))
                    runtime.build(selected);
                if (ImGui.button(tr("cancel") + "##confirm_cancel", ImGui.getContentRegionAvailX(), 0f))
                    runtime.confirm(false);
            }
        }
        PluginSectionCard.render("##br_build_stats_details", tr("build_stats_details"), null,
                PluginSectionCard.SectionTone.NEUTRAL, false, () -> {
            int rails = runtime.roleCount(Role.RAILING);
            if (rails > 0) BridgeUi.wrap(tr("RAILING") + " " + rails);
            int lights = runtime.roleCount(Role.LIGHT);
            if (lights > 0) BridgeUi.wrap(tr("LIGHT") + " " + lights);
            int tracks = runtime.roleCount(Role.TRACK);
            if (tracks > 0) BridgeUi.wrap(tr("TRACK") + " " + tracks);
            int upper = runtime.count() - rails - lights - tracks;
            int approachWrites = 0;
            if (terrain != null) {
                var abut = terrain.abutments();
                int abutBlocks = abut == null || abut.isEmpty() ? 0 : abut.blocks();
                var ap = terrain.approach();
                if (ap != null && !ap.isEmpty())
                    approachWrites = ap.fillKeys().size() + ap.surfaceKeys().size() + ap.cutKeys().size();
                boolean hasPiers = !terrain.layout().stations().isEmpty();
                upper -= terrain.caps() + terrain.piers() + abutBlocks + approachWrites;
                int clears = ap == null ? 0 : ap.cutBlocks();
                BridgeUi.wrap(tr("plan_total") + " " + runtime.count()
                    + "   " + tr("solid_targets") + " " + (runtime.count() - clears));
                if (hasPiers) {
                    BridgeUi.wrap(tr("sampled") + " " + terrain.ground().size() + "   " + tr("upper") + " " + upper);
                    BridgeUi.wrap(tr("PIER_CAP") + " " + terrain.caps() + "   " + tr("PIER") + " " + terrain.piers());
                    int dry = terrain.ground().size() - terrain.wetColumns();
                    BridgeUi.wrap(tr("dry_piers") + " " + Math.max(0, dry)
                        + "   " + tr("wet_piers") + " " + terrain.wetColumns()
                        + "   " + tr("water_blocks") + " " + terrain.waterBlocks());
                    for (int i = 0; i < terrain.layout().stations().size(); i++) {
                        var station = terrain.layout().stations().get(i);
                        int min = Integer.MAX_VALUE, max = 0;
                        for (var foot : station.feet()) {
                            var g = terrain.ground().get(foot);
                            int h = terrain.layout().bottom(foot) - g.y() - 1;
                            min = Math.min(min, h);
                            max = Math.max(max, h);
                        }
                        BridgeUi.wrap(String.format(Locale.ROOT, "P%d  %s %d–%d",
                            i + 1, tr("pier_height"), min, max));
                    }
                } else {
                    BridgeUi.wrap(tr("upper") + " " + upper);
                }
                if (abut != null && !abut.isEmpty()) {
                    BridgeUi.wrap(tr("ABUTMENT_BODY") + " " + abut.blocks()
                        + "   " + tr("abutment_columns") + " " + abut.ground().size());
                    if (!abut.startCells().isEmpty())
                        BridgeUi.wrap(String.format(Locale.ROOT, "%s  %s %d–%d",
                            tr("START"), tr("abutment_height"), abut.startMin(), abut.startMax()));
                    if (!abut.endCells().isEmpty())
                        BridgeUi.wrap(String.format(Locale.ROOT, "%s  %s %d–%d",
                            tr("END"), tr("abutment_height"), abut.endMin(), abut.endMax()));
                }
                if (ap != null && !ap.isEmpty()) {
                    BridgeUi.wrap(tr("approach_plan_group"));
                    BridgeUi.wrap(tr("APPROACH_FILL") + " " + ap.fillBlocks()
                        + "   " + tr("APPROACH_SURFACE") + " " + ap.surfaceKeys().size());
                    BridgeUi.wrap(tr("approach_pave_count") + " " + ap.paveBlocks()
                        + "   " + tr("approach_reused") + " " + ap.reusedBlocks());
                    if (ap.cutBlocks() > 0) {
                        BridgeUi.wrap(tr("APPROACH_CUT") + " " + ap.cutBlocks()
                            + "   " + tr("approach_excav_formal_hint"));
                        BridgeUi.wrap(tr("approach_excav_preview_only"));
                    } else {
                        BridgeUi.wrap(tr("approach_no_cut"));
                    }
                }
            }
            BridgeUi.wrap(tr("deck_group") + " " + (upper - runtime.girderCount())
                + "   " + tr("MAIN_GIRDER") + " " + runtime.girderCount());
        });
        PluginSectionCard.render("##br_plan_inspector", tr("plan_inspector"), null,
                PluginSectionCard.SectionTone.NEUTRAL, false, () -> inspector.render(runtime.currentPlan()));
        if (selected.source() != null) {
            BridgeUi.wrap(tr("road_only"));
            if (ImGui.button(tr("road_detach_buildable") + "##road_detach_gen")) {
                detachRoadBridge();
                return;
            }
            if (ImGui.isItemHovered()) UIUtils.setTooltip(tr("tip_road_detach_buildable"));
            if (lastComparison != null) {
                if (!runtime.current(lastComparison)) {
                    clearComparison();
                } else {
                    var status = ownershipWatch.poll(System.nanoTime());
                    if (status != BridgeOwnership.Watch.Status.CURRENT) {
                        clearComparison();
                        error = status == BridgeOwnership.Watch.Status.CHANGED
                            ? "road_ownership_changed" : "road_ownership_invalid";
                    }
                }
            }
            if (ImGui.button(tr("road_compare"))) {
                clearComparison();
                try {
                    var review = runtime.compareRoad(selected);
                    ownershipWatch = new BridgeOwnership.Watch(session.ownership(review.snapshot()),
                        review.binding(), java.util.concurrent.ForkJoinPool.commonPool());
                    lastComparison = review;
                    error = null;
                } catch (RuntimeException stale) {
                    error = "road_ownership_invalid".equals(stale.getMessage()) ? "road_ownership_invalid"
                        : "road_compare_budget".equals(stale.getMessage()) ? "road_compare_budget" : "road_source";
                }
            }
            if (lastComparison != null && lastComparison.survey() != null
                    && ImGui.button(tr("road_recheck"))) {
                try {
                    var check = runtime.recheckRoad(selected, lastComparison);
                    lastComparison = check.review();
                    omittedClears = check.result().omittedClears().size();
                    roadAudit = check.audit();
                } catch (RuntimeException invalid) {
                    clearComparison();
                    error = switch (String.valueOf(invalid.getMessage())) {
                        case "permission", "busy", "road_ownership_invalid" -> invalid.getMessage();
                        default -> "road_source";
                    };
                }
            }
            if (runtime.current(lastComparison)) {
                if (omittedClears >= 0) {
                    wrappedStatus(roadAudit != null ? PluginUiColors.STATUS_OK : PluginUiColors.WARNING,
                        roadAudit == null ? tr("road_audit_blocked")
                            : tr("road_audit") + " " + roadAudit.roadWrites() + " / " + roadAudit.bridgeWrites()
                                + " / " + roadAudit.sharedSurfaces());
                }
                PluginSectionCard.render("##br_road_diag_details", tr("road_diagnostics_details"), null,
                        PluginSectionCard.SectionTone.NEUTRAL, false, () -> {
                if (omittedClears >= 0) BridgeUi.wrap(tr("road_recheck_result") + " " + omittedClears);
                var c = lastComparison.comparison();
                var report = lastComparison.seams();
                var ownership = lastComparison.ownership();
                BridgeUi.wrap(tr("road_ownership") + " " + ownership.active() + " / "
                    + ownership.competing() + " / " + ownership.released());
                if (ownership.stale() || ownership.released() > 0)
                    BridgeUi.wrap(tr("road_ownership_protect"));
                BridgeUi.wrap(tr("road_space") + " " + report.below() + " / " + report.overhead()
                    + " / " + report.competingDesigns());
                BridgeUi.wrap(tr("road_detail") + " " + report.accentColumns() + " / " + report.raisedEdges());
                BridgeUi.wrap(report.seamColumns() == 0 ? tr("road_seam_unknown")
                    : tr("road_seam") + " " + report.seamColumns() + " / " + report.missing() + " / " + report.steps());
                BridgeUi.wrap(tr("road_last") + " " + c.overlappingWrites() + " / "
                    + c.differingTargets() + " / " + c.unmatchedSurfaces());
                BridgeUi.wrap(tr("road_expected") + " " + c.differentSurfaceMaterials() + " / "
                    + c.changedRoadTargets() + " / " + c.changedRoadLayers());
                if (c.coverage().isPresent()) {
                    var coverage = c.coverage().get();
                    BridgeUi.wrap(tr("road_reverse") + " " + coverage.expected() + " / " + coverage.roadOnly());
                    var split = c.partition().orElseThrow();
                    BridgeUi.wrap(tr("road_boundary") + " " + split.count(BridgeRoadImport.Boundary.SHARED)
                        + " / " + split.count(BridgeRoadImport.Boundary.END_SHARED)
                        + " / " + split.count(BridgeRoadImport.Boundary.END_EXTRA));
                    BridgeUi.wrap(tr("road_extra") + " " + split.count(BridgeRoadImport.Boundary.DECK_EXTRA)
                        + " / " + split.count(BridgeRoadImport.Boundary.HEIGHT_MISMATCH)
                        + " / " + split.otherOverlaps().size());
                    var p = coverage.firstRoadOnly();
                    if (p != null) BridgeUi.wrap(tr("road_uncovered") + " " + p.x() + ", " + p.y() + ", " + p.z());
                } else BridgeUi.wrap(tr("road_reverse_unknown"));
                if (c.candidates().isPresent()) {
                    var pair = c.candidates().get();
                    BridgeUi.wrap(tr("road_candidates") + " " + pair.road().size() + " / " + pair.bridge().size()
                        + " / " + pair.heldOutside().size() + " / " + pair.clippedBody().size());
                    if (!pair.excludedSubgrade().isEmpty())
                        BridgeUi.wrap(tr("road_excluded_subgrade") + " " + pair.excludedSubgrade().size());
                    BridgeUi.wrap(tr("road_candidate_conflicts") + " " + pair.duplicates().size()
                        + " / " + pair.protectedWrites().size() + " / " + pair.unresolved().size());
                    if (!pair.protectedWrites().isEmpty()) {
                        BridgeUi.wrap(tr("road_protected_detail") + " " + pair.protectedClears()
                            + " / " + (pair.protectedWrites().size() - pair.protectedClears()));
                        var survey = lastComparison.survey();
                        if (survey != null && pair.protectedClears() > 0) {
                            BridgeUi.wrap(tr("road_survey") + " " + survey.air() + " / "
                                + survey.occupied() + " / " + survey.unknown());
                            var blocked = survey.firstBlocked();
                            if (blocked != null) BridgeUi.wrap(tr("road_survey_blocked") + " "
                                + blocked.x() + ", " + blocked.y() + ", " + blocked.z());
                        }
                        for (var purpose : RoadSectionView.Clearance.values()) {
                            var count = pair.clearCounts().get(purpose);
                            if (count != null) BridgeUi.wrap(tr("road_clear_" + purpose.name().toLowerCase(java.util.Locale.ROOT))
                                + " " + count);
                        }
                    }
                    var conflict = pair.firstConflict();
                    if (conflict != null) BridgeUi.wrap(tr("road_candidate_xyz") + " "
                        + conflict.x() + ", " + conflict.y() + ", " + conflict.z());
                } else BridgeUi.wrap(tr("road_candidate_unknown"));
                if (c.firstGap() != null) {
                    var gap = c.firstGap();
                    BridgeUi.wrap(tr("road_gap") + " " + gap.x() + ", " + gap.y() + ", " + gap.z());
                }
                if (c.firstOverlap() != null) {
                    var pos = c.firstOverlap();
                    String rawRoles = c.firstRoles() == null ? "" : c.firstRoles();
                    String rolesLabel = java.util.Arrays.stream(rawRoles.split("[,/\\s]+"))
                        .filter(token -> !token.isBlank())
                        .map(BridgePanel::trOrRaw)
                        .collect(java.util.stream.Collectors.joining(" / "));
                    BridgeUi.wrap(pos.x() + ", " + pos.y() + ", " + pos.z() + "  " + rolesLabel);
                }
                });
            }
        }
    }

    private void detachRoadBridge() {
        if (selected == null || selected.source() == null) return;
        String nextName = selected.name() + " (" + tr("road_detached_suffix") + ")";
        if (nextName.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > BridgeProject.NAME_BYTES) {
            nextName = tr("default_name") + " " + (session.project().bridges().size() + 1);
        }
        add(BridgeRoadImport.detachCopy(selected, nextName));
    }

    private Alignment draftAlignment() {
        boolean blank = java.util.Arrays.stream(coords).allMatch(v -> v.get().isBlank());
        return blank ? null : new Alignment(Space.WORLD_XZ,
            number(coords[0]), number(coords[1]), number(coords[2]), number(coords[3]), pathShape);
    }

    Design edited() {
        Alignment a = draftAlignment();
        var palette = new EnumMap<Role, String>(Role.class);
        for (Role role : structure.roles()) palette.put(role, materials.get(role).get().strip());
        Box box = structure == Structure.BEAM_BOX
            ? new Box(boxWidth.get(), height.get(), hollow.get(), hollow.get() ? wall.get() : 0) : null;
        Twin twin = structure == Structure.BEAM_TWIN_GIRDER
            ? new Twin(spacing.get(), web.get(), flange.get(), height.get()) : null;
        SupportSpec spec = piers.get() ? new SupportSpec(automatic.get() ? LayoutMode.AUTO : LayoutMode.MANUAL,
            automatic.get() ? preferred.get() : 0, pierType, pierWidth.get(), pierDepth.get(),
            pierType == Pier.DOUBLE ? pierGap.get() : 0, capWidth.get(), capDepth.get(), capHeight.get(),
            capState.get().strip(), pierState.get().strip(), allowWater.get()) : null;
        AbutmentSpec abut = null;
        if (abutments.get()) {
            WingSpec wing = abutType == AbutmentType.WING_WALL
                ? new WingSpec(wingLength.get(), wingAngle.get(), wingThickness.get()) : null;
            StepSpec step = abutType == AbutmentType.STEPPED
                ? new StepSpec(stepCount.get(), stepRun.get(), stepRise.get()) : null;
            abut = new AbutmentSpec(abutPlacement, abutType, abutWidth.get(), abutDepth.get(),
                abutState.get().strip(), wing, step);
        }
        ApproachSpec approach = null;
        if (approachOn.get()) {
            Integer w = approachWidthMode != ApproachWidthMode.INHERIT_DECK ? approachWidth.get() : null;
            Double ty = approachTargetMode == ApproachTargetMode.MANUAL
                ? (double) approachTargetY.get() : null;
            String surf = approachSurfaceState.get().strip();
            String fill = approachFillState.get().strip();
            approach = new ApproachSpec(approachPlacement, approachLength.get(), approachWidthMode, w,
                approachTargetMode, ty,
                surf.isBlank() ? null : surf, fill.isBlank() ? null : fill,
                approachPave.get(), approachExcavate.get());
        }
        int spans = spec == null ? Integer.parseInt(dimensions[1].get()) : automatic.get() ? 1 : manual.get();
        Section section = new Section(structure, spans, number(dimensions[2]), number(dimensions[3]),
            palette, box, twin, spec, abut, approach, cross.value(),
            structure == Structure.ARCH ? new BridgeArch(archShape, archWeb, rise.get(), archThickness.get(),
                ribWidth.get(), paired.get(), archSpacing.get()) : null,
            structure == Structure.FRAME ? new BridgeFrame(frameKind, frameMin.get(), frameMax.get(), transition.get(),
                legHeight.get(), legWidth.get(), legDepth.get(), frameKind == BridgeFrame.Kind.STRAIGHT ? 0 : spread.get()) : null,
            structure == Structure.TRUSS ? new BridgeTruss(trussPattern, trussPosition, trussHeight.get(),
                panels.get(), chordWidth.get(), webWidth.get(), overhead.get()) : null,
            structure == Structure.STAYED ? new BridgeStay(stayTower, stayPattern, towerHeight.get(), stayCount.get())
                : structure == Structure.SUSPENSION ? new BridgeStay(BridgeStay.Tower.H, BridgeStay.Pattern.FAN,
                    towerHeight.get(), 0, new BridgeSuspension(sag.get(), hangerSpacing.get(), anchorHeight.get(), anchorWidth.get(), anchorDepth.get())) : null,
            structure == Structure.TRESTLE ? new BridgeTrestle(brace, bentHeight.get(), transomDepth.get()) : null,
            covered.get() ? new BridgeCover(gabled.get(), coverHeight.get(), coverSpacing.get(),
                gabled.get() ? coverPitch.get() : 0, walls.get(), postState.get().strip(), roofState.get().strip()) : null,
            (decorSmoothGrade.get() || decorPierFooting.get() || decorPortalLights.get())
                ? new BridgeDecor(decorSmoothGrade.get(), decorPierFooting.get(), decorPortalLights.get(),
                    decorLightState.get().strip()) : null);
        return selected.edit(name.get().strip(), a, number(dimensions[0]), section, profile, this.spans);
    }

    private static double number(ImString field) {
        return Double.parseDouble(field.get().strip());
    }

    void edit(Supplier<Design> action) {
        if (!runtime.designEditsAllowed()) {
            error = "busy";
            return;
        }
        try {
            Design previous = selected;
            Design next = action.get();
            if (previous == null || !previous.id().equals(next.id()) || !session.project().bridges().contains(previous))
                throw new IllegalArgumentException("revision");
            session.commit(session.project().replace(next));
            designUndoStack.push(previous);
            while (designUndoStack.size() > MAX_DESIGN_HISTORY) designUndoStack.removeLast();
            designRedoStack.clear();
            select(next);
        } catch (IOException failure) {
            error = "save_error";
            LoggerFactory.getLogger(BridgePanel.class).error("Cannot save bridge edit", failure);
        } catch (NumberFormatException invalid) {
            error = "number_error";
        } catch (IllegalArgumentException invalid) {
            error = BridgeRuntime.validationDiagnostic(invalid);
        } catch (ArithmeticException overflow) {
            error = "invalid_revision";
        }
    }

    private void beginNewBridgeFromCanvas() {
        if (dirty || deleting || !runtime.designEditsAllowed()) {
            error = dirty ? null : "busy";
            return;
        }
        if (host == null || host.appState() == null) {
            error = "pick_line";
            return;
        }
        // Fast path: canvas already has one or more valid centerlines selected.
        List<com.plot.core.model.Shape> preselected = BridgeCenterlinePickSession.findAdoptableShapes(
            host.appState().getSelectedShapes());
        if (!preselected.isEmpty()) {
            try {
                createBridgesFromPickedShapes(preselected);
                return;
            } catch (RuntimeException failure) {
                error = BridgeRuntime.diagnostic(failure);
            }
        }
        activateSelectTool();
        centerlinePick.begin(host.appState());
        error = null;
    }

    private void cancelCenterlinePick() {
        if (host != null && host.appState() != null) centerlinePick.cancel(host.appState());
        else centerlinePick.cancel(null);
    }

    private void tickCenterlinePick() {
        if (!centerlinePick.isActive() || host == null || host.appState() == null) return;
        applyCenterlinePickOutcome(centerlinePick.tick(host.appState()));
    }

    private void applyCenterlinePickOutcome(BridgeCenterlinePickSession.Outcome outcome) {
        if (outcome == null) return;
        switch (outcome.result()) {
            case SUCCESS -> {
                try {
                    createBridgesFromPickedShapes(outcome.paths());
                } catch (RuntimeException failure) {
                    error = BridgeRuntime.diagnostic(failure);
                }
            }
            case NEED_SELECTION -> error = "new_pick_need_selection";
            case NO_VALID -> error = "pick_line";
            case CANCELLED -> error = null;
            default -> { }
        }
    }

    private void activateSelectTool() {
        if (host == null || host.tools() == null || host.appState() == null) return;
        var select = host.tools().getTool("select");
        if (!(select instanceof BaseTool base)) return;
        host.tools().setActiveTool(select);
        host.appState().setCurrentTool(base);
    }

    private void createBridgesFromPickedShapes(List<com.plot.core.model.Shape> shapes) {
        if (shapes == null || shapes.isEmpty()) {
            error = "pick_line";
            return;
        }
        BridgeProject project = session.project();
        Design lastCreated = null;
        int nextIndex = project.bridges().size() + 1;
        for (com.plot.core.model.Shape shape : shapes) {
            Alignment alignment = runtime.toAlignment(shape);
            String bridgeName = tr("default_name") + " " + nextIndex++;
            Design draft = Design.draft(bridgeName).edit(
                bridgeName, alignment, 64, BridgeProject.PRESETS.get(BridgeProject.SLAB));
            try {
                var fitted = runtime.autoFitElevation(draft);
                draft = draft.edit(bridgeName, alignment, fitted.elevation(),
                    draft.section(), fitted.profile(), null);
            } catch (RuntimeException ignored) {
                // World terrain unavailable; keep default elevation Y=64.
            }
            project = project.add(draft);
            lastCreated = draft;
        }
        if (lastCreated != null) {
            commit(project, lastCreated);
            error = null;
        }
    }

    private void add(Design next) {
        commit(session.project().add(next), next);
    }

    private void commit(BridgeProject project, Design next) {
        if (!runtime.designEditsAllowed()) {
            error = "busy";
            return;
        }
        try {
            session.commit(project);
            select(next);
        } catch (IOException failure) {
            error = "save_error";
            LoggerFactory.getLogger(BridgePanel.class).error("Cannot save bridge project", failure);
        }
    }

    private void counts(int total, int sent, int verified, int unchanged, int failed, int waiting) {
        BridgeUi.wrap(PlotI18n.tr("plugin.bridge.counts", total, sent, verified, unchanged, failed, waiting,
            total - sent - unchanged - failed));
    }
}
