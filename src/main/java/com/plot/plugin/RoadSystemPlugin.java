package com.plot.plugin;

import com.plot.api.world.RoadSectionView;

import com.plot.api.geometry.Vec2d;
import com.plot.api.plugin.PluginState;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.earthwork.RoadEarthworkCorridorResolver;
import com.plot.plugin.road.earthwork.RoadEarthworkSurfaceSampler;
import com.plot.plugin.road.RoadGenerator;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadPathPickEscapeShortcutListener;
import com.plot.plugin.road.manager.RoadJunctionPropertyProvider;
import com.plot.plugin.road.manager.RoadNetworkManager;
import com.plot.plugin.road.manager.RoadPersistenceManager;
import com.plot.plugin.road.manager.RoadPreviewManager;
import com.plot.plugin.road.manager.RoadProjectStatus;
import com.plot.plugin.road.manager.RoadToolManager;
import com.plot.plugin.road.manager.RoadUIManager;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.RoadCorridorWorldBlockListener;
import com.plot.infrastructure.event.EventListener;
import com.plot.infrastructure.event.project.ProjectLoadedEvent;
import com.plot.infrastructure.event.project.ProjectSavedEvent;
import com.plot.ui.component.ExtensionPanelIcons;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 道路系统插件：负责生命周期编排，具体能力由各 Manager 承担。
 */
public class RoadSystemPlugin extends Plugin implements RoadJunctionPropertyProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadSystemPlugin");

    private Runnable detachSectionReader;
    private RoadSystemConfig config;

    /** Export only a current, flat, single straight edge. No preview refresh or selection change. */
    private RoadSectionView readSelectedSection() {
        if (networkManager == null || previewManager == null || !previewManager.isBuildPreviewCurrent()
                || networkManager.getSelectedEdgeIds().size() != 1) return null;
        var project = ctx().appState().getCurrentProject();
        var world = ctx().clientWorld().currentWorld();
        var projection = ctx().coordinates().captureProjection();
        if (project == null || project.getFilePath() == null || project.getFilePath().isBlank()
                || world == null || projection == null || !projection.isValid()) return null;
        var network = networkManager.getNetwork();
        String id = networkManager.getSelectedEdgeIds().getFirst();
        var edge = network.getEdge(id);
        var result = previewManager.getLastEdgeResults().get(id);
        if (edge == null || edge.getRoadId() == null || edge.getCenterlinePoints().size() != 2
                || result == null || !result.buildProfile.isActive() || result.profileBuildSamples.isEmpty()) return null;
        var road = network.getRoad(edge.getRoadId());
        if (road == null || !network.getStackCrossings().isEmpty()
                || network.getCrossings().values().stream().anyMatch(c -> c.involvesRoad(road.getId()))) return null;
        for (var nodeId : java.util.List.of(edge.getStartNodeId(), edge.getEndNodeId())) {
            var node = network.getNode(nodeId);
            if (node == null || node.isGradeSeparated() || node.isStackGradeSeparated()
                    || node.getConnectedEdgeIds().size() > 2) return null;
        }
        var a = projection.toWorld(edge.getCenterlinePoints().getFirst());
        var b = projection.toWorld(edge.getCenterlinePoints().getLast());
        double length = Math.hypot(b.x - a.x, b.y - a.y);
        if (length < 1 || Math.abs(length - result.buildProfile.endStation()) > .01) return null;
        int y = result.buildProfile.endElevation();
        if (result.profileBuildSamples.stream().anyMatch(s -> s.buildY() != y)) return null;
        int width = road.getWidth() == null ? config.getRoadWidth()
            : road.getCrossSection().copy().resolve(config).carriagewayWidth;
        return new RoadSectionView(project.getId(), java.nio.file.Path.of(project.getFilePath())
            .toAbsolutePath().normalize().toString(), ctx().clientWorld().worldSessionKey(),
            world.getRegistryKey().getValue().toString(), projection.toString(), road.getId(), id,
            networkManager.getNetworkRevision(), a.x, a.y, b.x, b.y, y, width, 0, length);
    }
    private final RoadProjectStatus status = new RoadProjectStatus();

    private RoadNetworkManager networkManager;
    private RoadPersistenceManager persistenceManager;
    private RoadPreviewManager previewManager;
    private RoadToolManager toolManager;
    private RoadUIManager uiManager;
    private RoadPathPickEscapeShortcutListener pathPickEscapeListener;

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

    public RoadSystemPlugin() {
        super(
            "road_system",
            "plugin.road_system.name",
            "plugin.road_system.desc",
            ExtensionPanelIcons.ROAD_SYSTEM
        );
    }

    @Override
    public void onEnable() {
        config = RoadSystemConfig.load(RoadSystemConfig.class, getId());
        if (config == null) {
            config = new RoadSystemConfig(getId());
        }

        RoadNetworkGenerator.installClientWorldAccess(ctx().clientWorld());
        networkManager = new RoadNetworkManager(config, status);
        persistenceManager = new RoadPersistenceManager(getDataFolder(), status, ctx());
        previewManager = new RoadPreviewManager(status, ctx());
        previewManager.setPendingNetworkEditCheck(networkManager::hasPendingNetworkEdit);
        previewManager.setLiveNetworkLookup(networkManager::getNetwork);
        networkManager.setOnNetworkChanged(previewManager::handleNetworkChanged);
        toolManager = new RoadToolManager(status, ctx());
        pathPickEscapeListener = new RoadPathPickEscapeShortcutListener(toolManager);
        ctx().shortcuts().addListener(pathPickEscapeListener);
        uiManager = new RoadUIManager(
            networkManager, previewManager, persistenceManager, toolManager, status, ctx());
        toolManager.setPathsPickedHandler(paths -> {
            networkManager.adoptSelectedPaths(paths);
            uiManager.onPathsPicked();
        });

        try {
            RoadGenerator roadGenerator = new RoadGenerator(config, ctx().coordinates(), ctx().projection());
            previewManager.setNetworkGenerator(new RoadNetworkGenerator(roadGenerator));
            RoadCorridorWorldBlockListener.register();
        } catch (Exception e) {
            rollbackEnablePartialState();
            LOGGER.error("初始化道路生成器失败: {}", e.getMessage(), e);
            throw new RuntimeException("道路插件初始化失败", e);
        }

        try {
            ctx().events().subscribe(this, ProjectLoadedEvent.class, projectLoadedListener);
            ctx().events().subscribe(this, ProjectSavedEvent.class, projectSavedListener);
            persistenceManager.loadForCurrentProject(
                network -> {
                    previewManager.clearTerrainProfileCache();
                    RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
                    networkManager.setNetwork(network);
                },
                () -> {
                    networkManager.getHistory().clear();
                    networkManager.resetSelection();
                });
            detachSectionReader = RoadSectionView.register(this::readSelectedSection);
        } catch (Exception e) {
            ctx().events().unsubscribeOwner(this);
            rollbackEnablePartialState();
            LOGGER.error("加载当前项目失败: {}", e.getMessage(), e);
            throw e;
        }
    }

    /** onEnable 中途失败时卸下已挂的快捷键监听，避免泄漏。 */
    private void rollbackEnablePartialState() {
        if (pathPickEscapeListener != null) {
            ctx().shortcuts().removeListener(pathPickEscapeListener);
            pathPickEscapeListener = null;
        }
        RoadCorridorWorldBlockListener.setEnabled(false);
        RoadNetworkGenerator.installClientWorldAccess(null);
    }

    @Override
    public void onDeactivate() {
        if (toolManager != null) {
            toolManager.cancel();
        }
        if (uiManager != null) {
            uiManager.discardFloatingEditorSessions();
            uiManager.onDeactivate();
        }
        super.onDeactivate();
    }

    @Override
    public void hideCanvasPreviews() {
        if (uiManager != null) {
            uiManager.hideCanvasPreviews();
        } else if (toolManager != null) {
            toolManager.cancel();
            if (previewManager != null) {
                previewManager.clearPreview();
            }
        }
    }

    @Override
    public void onDisable() {
        if (detachSectionReader != null) detachSectionReader.run();
        detachSectionReader = null;
        if (previewManager != null) {
            previewManager.shutdownAsyncExecutor();
        }
        if (persistenceManager != null && networkManager != null) {
            persistenceManager.saveOnDisable(networkManager.getNetwork());
        }
        if (uiManager != null) {
            uiManager.discardFloatingEditorSessions();
        }
        if (previewManager != null) {
            previewManager.clearPreview();
            previewManager.clearTerrainProfileCache();
            previewManager.clearIncrementalGenerationCache();
        }
        RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
        RoadCorridorWorldBlockListener.setEnabled(false);
        RoadNetworkGenerator.installClientWorldAccess(null);
        if (uiManager != null) {
            uiManager.invalidateDiagnosisCaches();
        }
        if (toolManager != null) {
            toolManager.cancel();
        }
        if (pathPickEscapeListener != null) {
            ctx().shortcuts().removeListener(pathPickEscapeListener);
            pathPickEscapeListener = null;
        }

        ctx().events().unsubscribeOwner(this);
        if (config != null) {
            config.save();
        }
    }

    @Override
    public void render() {
        if (config == null) {
            return;
        }
        uiManager.render();
    }

    @Override
    public void renderDeferredModals() {
        if (config == null) {
            return;
        }
        uiManager.renderDeferredModals();
        if (isEnabled()
                && uiManager != null
                && getState() == PluginState.ACTIVE
                && ctx().shouldShowCanvasOverlays()) {
            uiManager.renderCanvasOverlay();
        }
    }

    @Override
    public boolean hasJunctionPropertyContent() {
        return uiManager.hasJunctionPropertyContent();
    }

    @Override
    public void renderJunctionPropertySection() {
        uiManager.renderJunctionPropertySection();
    }

    @Override
    public String getPropertySectionTitleKey() {
        return uiManager.getPropertySectionTitleKey();
    }

    private void onProjectLoaded(String filePath) {
        if (uiManager != null) {
            uiManager.discardFloatingEditorSessions();
        }
        persistenceManager.onProjectLoaded(
            filePath,
            network -> {
                previewManager.clearTerrainProfileCache();
                previewManager.clearIncrementalGenerationCache();
                RoadCorridorTerrainPrefetch.notifyWorldSessionReset();
                if (uiManager != null) {
                    uiManager.invalidateDiagnosisCaches();
                }
                networkManager.setNetwork(network);
            },
            () -> {
                networkManager.getHistory().clear();
                networkManager.resetSelection();
            });
    }

    private void onProjectSaved(String filePath) {
        persistenceManager.onProjectSaved(filePath);
        persistenceManager.saveNetworkFile(
            persistenceManager.getCurrentNetworkPath(),
            networkManager.getNetwork());
    }

    public java.util.List<RoadEarthworkSurfaceSampler.EdgeRef> listEarthworkRoadEdges() {
        if (networkManager == null) {
            return java.util.List.of();
        }
        return RoadEarthworkSurfaceSampler.listEdgeRefs(networkManager.getNetwork());
    }

    public Integer sampleEarthworkDesignY(String edgeId, Vec2d planPoint) {
        if (networkManager == null) {
            return null;
        }
        return RoadEarthworkSurfaceSampler.sampleDesignSurfaceY(networkManager.getNetwork(), edgeId, planPoint);
    }

    public boolean hasEarthworkDesignElevation(String edgeId) {
        if (networkManager == null) {
            return false;
        }
        return RoadEarthworkSurfaceSampler.hasResolvableDesignElevation(
            networkManager.getNetwork(), edgeId);
    }

    /** Full corridor region with holes for earthwork import (replaces outer-only outline). */
    public com.plot.core.geometry.RegionGeometry resolveEarthworkCorridorRegion(
            String edgeId,
            int extraMarginBlocks) {
        if (networkManager == null || config == null || edgeId == null || edgeId.isBlank()) {
            return com.plot.core.geometry.RegionGeometry.empty();
        }
        com.plot.api.world.ICoordinateService coordinates = null;
        try {
            coordinates = ctx().coordinates();
        } catch (RuntimeException ignored) {
            // Unit / headless callers may lack a live host; identity scale then.
        }
        return RoadEarthworkCorridorResolver.resolveRegion(
            networkManager.getNetwork(),
            networkManager.getNetwork().getEdge(edgeId),
            config,
            extraMarginBlocks,
            coordinates);
    }

    public List<Vec2d> resolveEarthworkRoadCenterline(String edgeId) {
        if (networkManager == null || edgeId == null || edgeId.isBlank()) {
            return List.of();
        }
        return RoadEarthworkCorridorResolver.resolveCenterline(
            networkManager.getNetwork(),
            networkManager.getNetwork().getEdge(edgeId));
    }
}
