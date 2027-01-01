package com.plot.plugin;

import com.plot.api.plugin.PluginState;
import com.plot.core.model.Project;
import com.plot.core.model.Shape;
import com.plot.infrastructure.event.EventListener;
import com.plot.infrastructure.event.project.ProjectLoadedEvent;
import com.plot.infrastructure.event.project.ProjectSavedEvent;
import com.plot.plugin.pattern.PatternGenerator;
import com.plot.plugin.pattern.PatternGeometryUtils;
import com.plot.plugin.pattern.PatternPickEscapeShortcutListener;
import com.plot.plugin.pattern.overlay.PatternFootprintOverlayRenderer;
import com.plot.plugin.pattern.ui.PatternPluginState;
import com.plot.plugin.pattern.ui.PatternUiContext;
import com.plot.plugin.pattern.ui.PatternUIManager;
import com.plot.ui.canvas.CanvasCamera;
import com.plot.ui.canvas.CanvasOverlayRegistry;
import com.plot.ui.component.ExtensionPanelIcons;
import imgui.ImDrawList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import java.nio.file.Path;

/**
 * 图案生成器插件：认领铺装区域并按程序化图案替换地表方块。
 */
public class PatternPlugin extends Plugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/PatternPlugin");
    static final String DEFAULT_PROJECT_FILE = "default.json";

    private final Object projectLock = new Object();
    private final PatternPluginState pluginState = new PatternPluginState();

    private PatternUiContext uiContext;
    private PatternUIManager uiManager;
    private PatternPickEscapeShortcutListener pickEscapeListener;
    private final CanvasOverlayRegistry.Overlay footprintOverlay = this::renderFootprintOverlay;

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

    public PatternPlugin() {
        super(
            "pattern",
            "plugin.pattern.name",
            "plugin.pattern.desc",
            ExtensionPanelIcons.PATTERN
        );
    }

    @Override
    public void onEnable() {
        PatternGenerator patternGenerator;
        try {
            Path pluginDataDir = getDataFolder().toPath();
            patternGenerator = new PatternGenerator(ctx().coordinates(), ctx().projection(), pluginDataDir);
            
            // 初始化预设库
            com.plot.plugin.pattern.model.PatternPresetLibrary presetLibrary =
                new com.plot.plugin.pattern.model.PatternPresetLibrary(pluginDataDir);
            pluginState.setPresetLibrary(presetLibrary);
        } catch (Exception e) {
            LOGGER.error("初始化图案生成器失败: {}", e.getMessage(), e);
            throw new RuntimeException("图案插件初始化失败", e);
        }

        uiContext = new PatternUiContext(ctx(), pluginState, projectLock);
        uiContext.setPluginDataDir(getDataFolder().toPath());
        uiContext.setPatternGenerator(patternGenerator);
        uiManager = new PatternUIManager(uiContext);

        ctx().events().subscribe(this, ProjectLoadedEvent.class, projectLoadedListener);
        ctx().events().subscribe(this, ProjectSavedEvent.class, projectSavedListener);
        pickEscapeListener = new PatternPickEscapeShortcutListener(
            uiContext.pickSession(),
            msg -> {
                if (uiContext != null) {
                    uiContext.setProjectStatus(msg);
                }
            });
        ctx().shortcuts().addListener(pickEscapeListener);
        CanvasOverlayRegistry.register(footprintOverlay);
        loadProjectForCurrentProject();
    }

    private static final java.util.concurrent.ExecutorService ASYNC_PERSIST =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Plot-PatternPersist");
            t.setDaemon(true);
            return t;
        });

    @Override
    public void onDeactivate() {
        // 无论插件是否启用都应该执行持久化操作，确保数据不丢失
        ASYNC_PERSIST.execute(this::persistProject);
        hideCanvasPreviews();
        super.onDeactivate();
    }

    @Override
    public void hideCanvasPreviews() {
        if (uiContext != null) {
            uiContext.pickSession().cancel();
            uiContext.clearPreview();
        }
    }

    @Override
    public void onDisable() {
        persistProject();
        hideCanvasPreviews();
        try {
            ctx().events().unsubscribeOwner(this);
        } catch (Exception e) {
            LOGGER.error("取消事件订阅失败: {}", e.getMessage(), e);
        }
        if (pickEscapeListener != null) {
            ctx().shortcuts().removeListener(pickEscapeListener);
            pickEscapeListener = null;
        }
        CanvasOverlayRegistry.unregister(footprintOverlay);
    }

    private void renderFootprintOverlay(ImDrawList drawList, CanvasCamera camera) {
        if (!isEnabled() || uiContext == null) {
            return;
        }
        if (getState() != PluginState.ACTIVE || !ctx().shouldShowCanvasOverlays()) {
            return;
        }
        synchronized (projectLock) {
            List<Shape> pickCandidates = List.of();
            if (uiContext.pickSession().isActive()) {
                List<Shape> accumulated = uiContext.pickSession().getAccumulatedRegions();
                pickCandidates = !accumulated.isEmpty()
                    ? accumulated
                    : PatternGeometryUtils.findAdoptableRegions(ctx().appState().getSelectedShapes());
            }
            PatternFootprintOverlayRenderer.render(
                drawList,
                camera,
                uiContext.project(),
                uiContext.selection().ids(),
                uiContext.selection().primaryId(),
                pickCandidates);
        }
    }

    @Override
    public void render() {
        if (uiManager != null && isEnabled()) {
            synchronized (projectLock) {
                uiManager.render();
            }
        }
    }

    @Override
    public void renderDeferredModals() {
        if (uiManager != null && isEnabled()) {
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
            uiContext.onProjectLoaded(filePath, getProjectsDir());
        }
    }

    private void onProjectSaved(String filePath) {
        if (uiContext == null) {
            return;
        }
        synchronized (projectLock) {
            uiContext.onProjectSaved(filePath, getProjectsDir());
        }
    }

    private void persistProject() {
        if (uiContext != null) {
            synchronized (projectLock) {
                uiContext.persistProject(getProjectsDir());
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
        Path file = getProjectsDir().resolve(DEFAULT_PROJECT_FILE);
        if (uiContext.loadProjectFile(file)) {
            uiContext.setCurrentProjectFile(DEFAULT_PROJECT_FILE);
        }
    }

    private Path getProjectsDir() {
        return getDataFolder().toPath().resolve("projects");
    }
}
