package com.plot.plugin;

import com.plot.core.model.Project;
import com.plot.core.persistence.ContentFingerprint;
import com.plot.core.persistence.ProjectPathResolver;
import com.plot.infrastructure.event.EventListener;
import com.plot.infrastructure.event.project.ProjectLoadedEvent;
import com.plot.infrastructure.event.project.ProjectSavedEvent;
import com.plot.plugin.config.EarthworkConfig;
import com.plot.core.model.Shape;
import com.plot.plugin.earthwork.EarthworkCutFillHeatmapRenderer;
import com.plot.plugin.earthwork.EarthworkEdgeTreatmentCanvasRenderer;
import com.plot.plugin.earthwork.pipeline.EarthworkGenerationResult;
import com.plot.plugin.earthwork.pipeline.EarthworkPipelines;
import com.plot.plugin.earthwork.EarthworkRegionGeometryCanvasRenderer;
import com.plot.plugin.earthwork.EarthworkSectionProfileCanvasRenderer;
import com.plot.plugin.earthwork.EarthworkSlopeDirectionCanvasRenderer;
import com.plot.plugin.earthwork.EarthworkPickEscapeShortcutListener;
import com.plot.plugin.earthwork.EarthworkRegionPickSession;
import com.plot.plugin.earthwork.EarthworkThreePointPickSession;
import com.plot.plugin.earthwork.EarthworkHolePickSession;
import com.plot.api.plugin.PluginState;
import com.plot.plugin.earthwork.overlay.EarthworkRegionOverlayController;
import com.plot.plugin.earthwork.overlay.EarthworkRegionOverlayEntry;
import com.plot.plugin.earthwork.overlay.EarthworkRegionOverlayRenderer;
import com.plot.plugin.earthwork.terrain.TerrainSnapshotCache;
import com.plot.plugin.earthwork.manager.EarthworkBuildManager;
import com.plot.plugin.earthwork.manager.EarthworkPreviewManager;
import com.plot.plugin.earthwork.manager.EarthworkUIManager;
import com.plot.plugin.earthwork.model.EarthworkProject;
import com.plot.plugin.earthwork.model.EarthworkProjectHistory;
import com.plot.api.building.BuildingPadElevationStatus;
import com.plot.api.building.IBuildingPadElevationService;
import com.plot.api.geometry.Vec2d;
import com.plot.plugin.earthwork.design.BuildingPadElevationService;
import com.plot.plugin.earthwork.grading.DesignTerrainGrid;
import com.plot.plugin.earthwork.ui.EarthworkUiContext;
import com.plot.ui.canvas.CanvasCamera;
import com.plot.ui.canvas.CanvasOverlayRegistry;
import com.plot.ui.component.ExtensionPanelIcons;
import com.plot.utils.PlotI18n;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Map;
import java.nio.file.Path;

/**
 * 土方平衡插件：负责生命周期与持久化编排，ImGui 界面由 {@link EarthworkUIManager} 承担。
 */
public class EarthworkPlugin extends Plugin implements IBuildingPadElevationService {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/EarthworkPlugin");
    private static final String DEFAULT_PROJECT_FILE = "default.json";
    private static final java.util.concurrent.ExecutorService ASYNC_PERSIST =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Plot-EarthworkPersist");
            t.setDaemon(true);
            return t;
        });

    private EarthworkConfig config;
    private final EarthworkProjectHistory projectHistory = new EarthworkProjectHistory();
    private final EarthworkRegionPickSession pickSession = new EarthworkRegionPickSession();
    private final EarthworkThreePointPickSession threePointPickSession = new EarthworkThreePointPickSession();
    private final EarthworkHolePickSession holePickSession = new EarthworkHolePickSession();
    private final TerrainSnapshotCache terrainSnapshotCache = new TerrainSnapshotCache();
    private final Object projectLock = new Object();
    private final ContentFingerprint.Tracker contentFingerprint = new ContentFingerprint.Tracker();

    private EarthworkUiContext uiContext;
    private EarthworkUIManager uiManager;
    private String currentProjectFile = DEFAULT_PROJECT_FILE;

    private final EventListener projectLoadedListener = event -> {
        if (event instanceof ProjectLoadedEvent loaded) {
            onProjectLoaded(loaded.getFilePath());
        }
    };
    private final EventListener projectSavedListener = event -> {
        if (event instanceof ProjectSavedEvent saved) {
            onProjectSaved(saved.getFilePath());
        }
    };

    private final CanvasOverlayRegistry.Overlay edgeTreatmentOverlay = this::renderEdgeTreatmentOverlay;
    private EarthworkPickEscapeShortcutListener pickEscapeListener;

    public EarthworkPlugin() {
        super(
            "earthwork_balance",
            "plugin.earthwork_balance.name",
            "plugin.earthwork_balance.desc",
            ExtensionPanelIcons.EARTHWORK
        );
    }

    @Override
    public void onEnable() {
        config = EarthworkConfig.load(EarthworkConfig.class, getId());
        if (config == null) {
            config = new EarthworkConfig(getId());
        }

        EarthworkPipelines.Bundle pipelines;
        try {
            pipelines = EarthworkPipelines.create(ctx().coordinates());
        } catch (Exception e) {
            LOGGER.error("初始化土方管线失败: {}", e.getMessage(), e);
            throw new RuntimeException("土方插件初始化失败", e);
        }

        EarthworkProject project = new EarthworkProject();
        final EarthworkUiContext[] contextHolder = new EarthworkUiContext[1];
        EarthworkPreviewManager previewManager = new EarthworkPreviewManager(
            ctx(), pipelines, terrainSnapshotCache,
            msg -> {
                if (contextHolder[0] != null) {
                    contextHolder[0].setProjectStatus(msg, contextHolder[0].previewManager().lastStatusLevel());
                }
            });
        EarthworkBuildManager buildManager = new EarthworkBuildManager(
            ctx(), terrainSnapshotCache, previewManager,
            msg -> {
                if (contextHolder[0] != null) {
                    contextHolder[0].setProjectStatus(msg, contextHolder[0].buildManager().lastStatusLevel());
                }
            });

        uiContext = new EarthworkUiContext(
            ctx(),
            config,
            project,
            projectHistory,
            pickSession,
            threePointPickSession,
            holePickSession,
            terrainSnapshotCache,
            previewManager,
            buildManager);
        contextHolder[0] = uiContext;
        uiContext.autoBalanceRef().set(config.isAdoptDefaultAutoBalance());
        uiContext.showGridRef().set(config.isShowGrid());
        uiContext.showEdgeTreatmentOverlayRef().set(config.isShowEdgeTreatmentOverlay());

        uiManager = new EarthworkUIManager(uiContext);

        ctx().events().subscribe(this, ProjectLoadedEvent.class, projectLoadedListener);
        ctx().events().subscribe(this, ProjectSavedEvent.class, projectSavedListener);
        pickEscapeListener = new EarthworkPickEscapeShortcutListener(
            pickSession, threePointPickSession, holePickSession,
            msg -> {
                if (uiContext != null) {
                    uiContext.setProjectStatus(msg);
                }
            });
        ctx().shortcuts().addListener(pickEscapeListener);
        CanvasOverlayRegistry.register(edgeTreatmentOverlay);
        loadProjectForCurrentProject();
    }

    @Override
    public void onDeactivate() {
        if (isEnabled()) {
            ASYNC_PERSIST.execute(this::persistProject);
        }
        hideCanvasPreviews();
        super.onDeactivate();
    }

    @Override
    public void hideCanvasPreviews() {
        pickSession.cancel();
        threePointPickSession.cancel();
        holePickSession.cancel();
        if (uiContext != null) {
            uiContext.clearPreview();
        }
    }

    @Override
    public void onDisable() {
        hideCanvasPreviews();
        persistProject();
        if (config != null) {
            config.save();
        }

        try {
            ctx().events().unsubscribeOwner(this);
        } catch (Exception e) {
            LOGGER.error("取消事件订阅失败: {}", e.getMessage(), e);
        }
        if (pickEscapeListener != null) {
            ctx().shortcuts().removeListener(pickEscapeListener);
            pickEscapeListener = null;
        }
        CanvasOverlayRegistry.unregister(edgeTreatmentOverlay);
    }

    @Override
    public void render() {
        if (uiManager != null) {
            long started = System.nanoTime();
            synchronized (projectLock) {
                uiManager.render();
            }
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            if (elapsedMs >= 20L) {
                LOGGER.warn("土方 UI 渲染耗时 {} ms", elapsedMs);
            }
        }
    }

    @Override
    public void renderDeferredModals() {
        if (uiManager != null) {
            uiManager.renderDeferredModals();
        }
    }

    private void renderEdgeTreatmentOverlay(imgui.ImDrawList drawList, CanvasCamera camera) {
        if (!isEnabled() || config == null || uiContext == null) {
            return;
        }
        if (getState() != PluginState.ACTIVE || !ctx().shouldShowCanvasOverlays()) {
            return;
        }
        synchronized (projectLock) {
            boolean pickActive = uiContext.pickSession().isActive();
            boolean showRegions = uiContext.showRegionOverlayRef().get() || pickActive;
            java.util.List<Shape> canvasShapes = resolveOverlayCanvasShapes();
            java.util.List<EarthworkRegionOverlayEntry> regionEntries =
                EarthworkRegionOverlayController.snapshot(
                    uiContext.project(),
                    uiContext.selectedRegionId(),
                    canvasShapes,
                    pickActive,
                    showRegions);
            if (!regionEntries.isEmpty()) {
                EarthworkRegionOverlayRenderer.render(drawList, camera, regionEntries);
            }

            if (uiContext.project().getRegionCount() <= 0 && !pickActive) {
                return;
            }
            EarthworkGenerationResult preview = uiContext.previewManager().getLastGenerationResult();
            if (preview != null
                && preview.designTerrainGrid != null
                && config.getWorkMode() != com.plot.plugin.earthwork.model.EarthworkWorkMode.QUICK) {
                EarthworkCutFillHeatmapRenderer.render(
                    drawList, camera, preview.designTerrainGrid, uiContext.project());
            }
            if (config.isShowEdgeTreatmentOverlay() && uiContext.project().getRegionCount() > 0) {
                EarthworkEdgeTreatmentCanvasRenderer.render(
                    drawList, camera, uiContext.project(), uiContext.selectedRegionId());
            }
            if (uiContext.project().getRegionCount() > 0) {
                EarthworkRegionGeometryCanvasRenderer.render(
                    drawList, camera, uiContext.project(), uiContext.selectedRegionId());
                EarthworkSlopeDirectionCanvasRenderer.render(
                    drawList, camera, uiContext.project(), uiContext.selectedRegionId());
            }
            // 与挖填热力一致：DIRTY 旧预览仍画剖切线；先画其它区半透明，再画选中区高亮
            if (preview != null && uiContext.previewManager().hasCachedPreview()) {
                String selectedZoneId = uiContext.selectedRegionId();
                var profiles = uiContext.sectionProfilesByZone();
                for (var entry : profiles.entrySet()) {
                    if (entry.getKey().equals(selectedZoneId)) {
                        continue;
                    }
                    EarthworkSectionProfileCanvasRenderer.render(
                        drawList, camera, entry.getValue(), uiContext.host().coordinates(), false,
                        uiContext.hoveredSectionWorldPoint(entry.getKey()));
                }
                if (selectedZoneId != null && !selectedZoneId.isBlank()) {
                    EarthworkSectionProfileCanvasRenderer.render(
                        drawList,
                        camera,
                        uiContext.sectionProfileForZone(selectedZoneId),
                        uiContext.host().coordinates(),
                        true,
                        uiContext.hoveredSectionWorldPoint(selectedZoneId));
                }
            }
        }
    }

    private java.util.List<Shape> resolveOverlayCanvasShapes() {
        if (!uiContext.pickSession().isActive()) {
            return java.util.List.of();
        }
        java.util.List<Shape> accumulated = uiContext.pickSession().getAccumulatedRegions();
        if (!accumulated.isEmpty()) {
            return accumulated;
        }
        return uiContext.host().appState().getSelectedShapes();
    }

    private void onProjectLoaded(String filePath) {
        if (filePath == null || filePath.isBlank() || uiContext == null) {
            return;
        }
        synchronized (projectLock) {
            String targetFile = ProjectPathResolver.sidecarFileName(filePath);
            Path file = getProjectsDir().resolve(targetFile);
            if (loadProjectFile(file)) {
                currentProjectFile = targetFile;
            }
        }
    }

    private void onProjectSaved(String filePath) {
        if (filePath == null || filePath.isBlank() || uiContext == null) {
            return;
        }
        synchronized (projectLock) {
            currentProjectFile = ProjectPathResolver.sidecarFileName(filePath);
            if (saveProjectFile(getProjectsDir().resolve(currentProjectFile))) {
                uiContext.setProjectStatus("");
            }
        }
    }

    private void persistProject() {
        synchronized (projectLock) {
            saveProjectFile(getProjectsDir().resolve(currentProjectFile));
        }
    }

    private boolean loadProjectFile(Path file) {
        if (uiContext == null) {
            return false;
        }
        try {
            EarthworkProject loaded = EarthworkProject.loadFrom(file);
            uiContext.setProject(loaded);
            projectHistory.clear();
            String firstRegionId = loaded.getRegions().isEmpty()
                ? ""
                : loaded.getRegions().keySet().iterator().next();
            uiContext.resetAfterProjectLoad(firstRegionId);
            return true;
        } catch (IOException e) {
            LOGGER.error("加载土方项目失败: {}", e.getMessage(), e);
            uiContext.setProjectStatus(PlotI18n.tr("plugin.earthwork.project.load_failed", file.getFileName()));
            return false;
        }
    }

    private void loadProjectForCurrentProject() {
        Project current = ctx().appState().getCurrentProject();
        if (current != null && current.getFilePath() != null && !current.getFilePath().isBlank()) {
            onProjectLoaded(current.getFilePath());
            return;
        }
        Path file = getProjectsDir().resolve(DEFAULT_PROJECT_FILE);
        if (loadProjectFile(file)) {
            currentProjectFile = DEFAULT_PROJECT_FILE;
        }
    }

    private boolean saveProjectFile(Path file) {
        if (file == null || uiContext == null) {
            return false;
        }
        EarthworkProject project = uiContext.project();
        try {
            String json = project.toJson();
            if (contentFingerprint.isUnchanged(json, file)) {
                LOGGER.debug("土方项目内容未变，跳过重复保存: {}", file.getFileName());
                return true;
            }
            project.saveTo(file);
            contentFingerprint.markSaved(json, file);
            return true;
        } catch (IOException e) {
            LOGGER.error("保存土方项目失败: {}", e.getMessage(), e);
            uiContext.setProjectStatus(PlotI18n.tr("plugin.earthwork.project.save_failed", file.getFileName()));
            return false;
        }
    }

    private Path getProjectsDir() {
        return getDataFolder().toPath().resolve("projects");
    }

    @Override
    public Integer resolveEarthworkOwnedPadElevation(String buildingId, java.util.List<Vec2d> footprintPoints) {
        return resolveBuildingPadDesignElevation(buildingId, footprintPoints);
    }

    @Override
    public BuildingPadElevationStatus describePadLink(String buildingId, java.util.List<Vec2d> footprintPoints) {
        return describeBuildingPadLink(buildingId, footprintPoints);
    }

    /**
     * 解析与建筑关联、由土方主导标高的 BUILDING_PAD 设计标高。
     * 垫层跟随建筑标高（{@code BUILDING_BASE_ELEVATION}）时返回 {@code null}，避免循环依赖。
     */
    public Integer resolveBuildingPadDesignElevation(String buildingId, java.util.List<Vec2d> footprintPoints) {
        synchronized (projectLock) {
            if (uiContext == null || buildingId == null || buildingId.isBlank()) {
                return null;
            }
            DesignTerrainGrid previewGrid = null;
            Map<String, Integer> zoneOffsets = Map.of();
            EarthworkGenerationResult preview = uiContext.previewManager().getLastGenerationResult();
            if (preview != null) {
                previewGrid = preview.designTerrainGrid;
                if (preview.balanceZoneVerticalOffsets != null) {
                    zoneOffsets = preview.balanceZoneVerticalOffsets;
                }
            }
            return BuildingPadElevationService.resolveEarthworkOwnedPadElevation(
                uiContext.project(),
                buildingId,
                footprintPoints,
                previewGrid,
                ctx().coordinates(),
                zoneOffsets
            ).orElse(null);
        }
    }

    public BuildingPadElevationStatus describeBuildingPadLink(
            String buildingId,
            java.util.List<Vec2d> footprintPoints) {
        synchronized (projectLock) {
            if (uiContext == null || buildingId == null || buildingId.isBlank()) {
                return BuildingPadElevationStatus.none();
            }
            DesignTerrainGrid previewGrid = null;
            Map<String, Integer> zoneOffsets = Map.of();
            EarthworkGenerationResult preview = uiContext.previewManager().getLastGenerationResult();
            if (preview != null) {
                previewGrid = preview.designTerrainGrid;
                if (preview.balanceZoneVerticalOffsets != null) {
                    zoneOffsets = preview.balanceZoneVerticalOffsets;
                }
            }
            return BuildingPadElevationService.describePadLink(
                uiContext.project(),
                buildingId,
                footprintPoints,
                previewGrid,
                ctx().coordinates(),
                zoneOffsets
            );
        }
    }
}
