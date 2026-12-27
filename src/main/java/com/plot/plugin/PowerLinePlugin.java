package com.plot.plugin;

import com.plot.core.model.Project;
import com.plot.infrastructure.event.EventListener;
import com.plot.infrastructure.event.project.ProjectLoadedEvent;
import com.plot.infrastructure.event.project.ProjectSavedEvent;
import com.plot.plugin.powerline.PowerLineGenerator;
import com.plot.plugin.powerline.PowerLinePickEscapeShortcutListener;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.preview.overlay.PowerLineCanvasPreviewOverlay;
import com.plot.plugin.powerline.preview.overlay.PowerLineCanvasPreviewRenderer;
import com.plot.plugin.powerline.preview.overlay.TowerPreviewMarker;
import com.plot.plugin.powerline.preview.overlay.TowerPreviewMarkerTooltip;
import com.plot.plugin.powerline.ui.PowerLinePluginState;
import com.plot.plugin.powerline.ui.PowerLineUiContext;
import com.plot.plugin.powerline.ui.PowerLineUIManager;
import com.plot.api.world.GhostBlockOwners;
import com.plot.api.world.IGhostBlockService;
import com.plot.api.plugin.PluginState;
import com.plot.ui.canvas.CanvasCamera;
import com.plot.ui.canvas.CanvasOverlayRegistry;
import com.plot.ui.component.ExtensionPanelIcons;
import com.plot.ui.component.UIUtils;
import imgui.ImDrawList;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 电力线路插件：认领走线 → 布置电线杆 → 生成下垂导线。
 */
public class PowerLinePlugin extends Plugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/PowerLinePlugin");
    static final String DEFAULT_PROJECT_FILE = "default.json";

    private final Object projectLock = new Object();
    private final PowerLinePluginState pluginState = new PowerLinePluginState();

    private PowerLineUiContext uiContext;
    private PowerLineUIManager uiManager;

    private final CanvasOverlayRegistry.Overlay canvasPreviewOverlay = this::renderCanvasPreviewOverlay;
    private PowerLinePickEscapeShortcutListener pickEscapeListener;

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

    public PowerLinePlugin() {
        super(
            "power_line",
            "plugin.powerline.name",
            "plugin.powerline.desc",
            ExtensionPanelIcons.POWER_LINE
        );
    }

    @Override
    public void onEnable() {
        PowerLineGenerator generator;
        try {
            generator = new PowerLineGenerator(ctx().coordinates(), ctx().projection());
        } catch (Exception e) {
            LOGGER.error("初始化电力线路生成器失败: {}", e.getMessage(), e);
            throw new RuntimeException("电力线路插件初始化失败", e);
        }

        uiContext = new PowerLineUiContext(ctx(), pluginState, projectLock);
        uiContext.setGenerator(generator);
        uiManager = new PowerLineUIManager(uiContext);
        clearStalePowerLineGhosts();

        ctx().events().subscribe(this, ProjectLoadedEvent.class, projectLoadedListener);
        ctx().events().subscribe(this, ProjectSavedEvent.class, projectSavedListener);
        pickEscapeListener = new PowerLinePickEscapeShortcutListener(
            uiContext.actions().pathPickSession(),
            () -> ctx().appState(),
            msg -> {
                if (uiContext != null) {
                    uiContext.state().setProjectStatus(
                        msg, com.plot.plugin.powerline.ui.ProjectStatusSeverity.INFO);
                }
            });
        ctx().shortcuts().addListener(pickEscapeListener);
        CanvasOverlayRegistry.register(canvasPreviewOverlay);
        loadProjectForCurrentProject();
    }

    private static final java.util.concurrent.ExecutorService ASYNC_PERSIST =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Plot-PowerLinePersist");
            t.setDaemon(true);
            return t;
        });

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
        if (uiContext != null) {
            uiContext.actions().pathPickSession().cancel(ctx().appState());
            uiContext.clearPreview();
        }
    }

    @Override
    public void onDisable() {
        if (uiContext != null) {
            uiContext.actions().pathPickSession().cancel(ctx().appState());
            uiContext.clearPreview();
        }
        persistProject();
        try {
            ctx().events().unsubscribeOwner(this);
        } catch (Exception e) {
            LOGGER.error("取消事件订阅失败: {}", e.getMessage(), e);
        }
        if (pickEscapeListener != null) {
            ctx().shortcuts().removeListener(pickEscapeListener);
            pickEscapeListener = null;
        }
        CanvasOverlayRegistry.unregister(canvasPreviewOverlay);
    }

    private void clearStalePowerLineGhosts() {
        IGhostBlockService ghosts = ctx().ghosts();
        if (ghosts != null) {
            ghosts.clearGhostBlocks(GhostBlockOwners.POWER_LINE);
        }
    }

    private void renderCanvasPreviewOverlay(ImDrawList drawList, CanvasCamera camera) {
        if (!isEnabled() || uiContext == null) {
            return;
        }
        if (getState() != PluginState.ACTIVE || !ctx().shouldShowCanvasOverlays()) {
            return;
        }
        synchronized (projectLock) {
            uiContext.state().setHoveredCanvasMarker(null);
            PowerLineFootprint line = uiContext.selection().primary(uiContext.project());
            PowerLineCanvasPreviewOverlay overlay = uiContext.state().getCanvasPreviewOverlay();
            if (line == null || overlay == null || !uiContext.hasValidPreview(line)) {
                return;
            }
            if (!line.getId().equals(overlay.lineId())) {
                return;
            }
            PowerLineCanvasPreviewRenderer.RenderResult result = PowerLineCanvasPreviewRenderer.render(
                drawList,
                camera,
                overlay,
                uiContext.state().getSelectedCanvasPoleSiteId());
            uiContext.state().setHoveredCanvasMarker(result.hoveredMarker());
            if (result.clickedPoleSiteId() != null && !result.clickedPoleSiteId().isBlank()) {
                uiContext.state().setSelectedCanvasPoleSiteId(result.clickedPoleSiteId());
            }
        }
    }

    @Override
    public void render() {
        synchronized (projectLock) {
            if (uiManager != null) {
                uiManager.render();
            }
            renderCanvasPreviewTooltip();
        }
    }

    private void renderCanvasPreviewTooltip() {
        if (uiContext == null) {
            return;
        }
        TowerPreviewMarker hovered = uiContext.state().getHoveredCanvasMarker();
        if (hovered == null) {
            return;
        }
        UIUtils.setTooltip(TowerPreviewMarkerTooltip.format(hovered));
    }

    @Override
    public void renderDeferredModals() {
        if (uiManager != null) {
            synchronized (projectLock) {
                uiManager.renderDeferredModals();
            }
        }
    }

    private void onProjectLoaded(String filePath) {
        if (uiContext == null) {
            return;
        }
        synchronized (projectLock) {
            uiContext.onProjectLoaded(filePath, getProjectsDir(), getDesignProjectsDir());
        }
    }

    private void onProjectSaved(String filePath) {
        if (uiContext == null) {
            return;
        }
        synchronized (projectLock) {
            uiContext.onProjectSaved(filePath, getProjectsDir(), getDesignProjectsDir());
        }
    }

    private void persistProject() {
        if (uiContext != null) {
            synchronized (projectLock) {
                uiContext.persistProject(getProjectsDir(), getDesignProjectsDir());
            }
        }
    }

    private void loadProjectForCurrentProject() {
        if (uiContext == null) {
            return;
        }
        Project current = ctx().appState().getCurrentProject();
        if (current != null && current.getFilePath() != null && !current.getFilePath().isBlank()) {
            onProjectLoaded(current.getFilePath());
            return;
        }
        uiContext.loadProjectForCurrentProject(
            getProjectsDir(),
            getDesignProjectsDir(),
            DEFAULT_PROJECT_FILE);
    }

    private Path getProjectsDir() {
        return getDataFolder().toPath().resolve("projects");
    }

    private Path getDesignProjectsDir() {
        return getDataFolder().toPath().resolve("pole-designs");
    }

    public List<PowerLineFootprint> listLines() {
        synchronized (projectLock) {
            if (uiContext == null) {
                return List.of();
            }
            return new ArrayList<>(uiContext.project().getLines().values());
        }
    }
}
