package com.plot.plugin;

import com.plot.core.model.Project;
import com.plot.ui.canvas.CanvasOverlayRegistry;
import com.plot.api.plugin.PluginState;
import com.plot.plugin.bridge.BridgeCoordinator;
import com.plot.plugin.bridge.BridgeCoordinator.Reason;
import com.plot.plugin.bridge.BridgePanel;
import com.plot.plugin.bridge.BridgeProjectEvents;
import com.plot.plugin.bridge.BridgeSession;
import com.plot.plugin.bridge.BridgeSession.Identity;
import com.plot.plugin.bridge.BridgeUi;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.ui.component.ExtensionPanelIcons;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImString;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Objects;

/** EventBus publishes synchronously. Serialize transitions with render, never call ImGui in a callback. */
public final class BridgeDesignerPlugin extends Plugin {
    private final CanvasOverlayRegistry.Overlay overlay = (draw, camera) -> {
        synchronized (this) {
            if (getState() == PluginState.ACTIVE && ctx().shouldShowCanvasOverlays() && this.panel != null) {
                this.panel.overlay(draw, camera);
            }
        }
    };
    private BridgeCoordinator coordinator;
    private BridgeProjectEvents events;
    private BridgeSession displayed;
    private BridgePanel panel;
    private long cycle;
    private boolean discarded;
    private boolean checkPreviousBuild;
    private boolean importError;
    private ImString sourcePath;

    public BridgeDesignerPlugin() {
        super("bridge_designer", "plugin.bridge.name", "plugin.bridge.desc", ExtensionPanelIcons.BRIDGE);
    }

    @Override
    public synchronized void onEnable() {
        if (events != null) return;
        if (coordinator == null) coordinator = new BridgeCoordinator(getDataFolder().toPath().resolve("projects"));
        long generation = ++cycle;
        events = new BridgeProjectEvents(ctx().events(), e -> switchProject(generation, e));
        try {
            events.start();
            CanvasOverlayRegistry.register(overlay);
            open(current(), Reason.ENABLE);
        } catch (RuntimeException failure) {
            onDisable();
            throw failure;
        }
    }

    private Identity current() {
        Project p = ctx().appState().getCurrentProject();
        return p == null ? null : new Identity(p.getId(), p.getFilePath());
    }

    private synchronized void switchProject(long generation, BridgeProjectEvents.Change change) {
        if (generation != cycle || change.projectId() == null) return;
        Identity event = new Identity(change.projectId(), change.path());
        if (event.equals(current())) open(event, change.kind() == BridgeProjectEvents.Kind.SAVE ? Reason.SAVE : Reason.LOAD);
    }

    private void open(Identity target, Reason reason) {
        if (target == null) coordinator.detach();
        else {
            Project p = ctx().appState().getCurrentProject();
            Identity origin = p != null && p.getSavedFromPath() != null
                ? new Identity(p.getId(), p.getSavedFromPath()) : null;
            coordinator.open(target, reason, origin);
        }
        if (coordinator.cause() != null) {
            LoggerFactory.getLogger(BridgeDesignerPlugin.class).error("Bridge project {}", coordinator.failure(), coordinator.cause());
        }
        if (displayed != coordinator.active()) releasePanel();
    }

    private void releasePanel() {
        if (panel != null && panel.hasPendingEdits()) discarded = true;
        if (panel != null) {
            checkPreviousBuild |= panel.hasUnsettledWork();
            panel.dispose();
        }
        displayed = null;
        panel = null;
        sourcePath = null;
        importError = false;
    }

    @Override
    public synchronized void onDisable() {
        cycle++;
        CanvasOverlayRegistry.unregister(overlay);
        if (events != null) events.close();
        events = null;
        releasePanel();
        if (coordinator != null) coordinator.detach();
    }

    @Override
    public synchronized void hideCanvasPreviews() {
        if (panel != null) panel.invalidatePreview();
    }

    @Override
    public synchronized void onDeactivate() {
        hideCanvasPreviews();
        if (panel != null) panel.cancelDelete();
        super.onDeactivate();
    }

    private static String tr(String key) {
        return PlotI18n.tr("plugin.bridge." + key);
    }

    private void recovery() {
        String key = switch (coordinator.failure()) {
            case LOAD_FAILED -> "load_error";
            case MIGRATION_FAILED -> coordinator.stale() ? "source_changed" : "migration_error";
            case SAVE_FAILED -> "save_error";
        };
        BridgeUi.wrap(tr(key));
        Identity source = coordinator.pendingSource();
        if (source != null) {
            ImGui.textUnformatted(source.temporary() ? tr("draft_source") : source.path());
            if (ImGui.button(tr("latest"))) { coordinator.useLatest(); return; }
            if (ImGui.button(tr("cancel_migration"))) { coordinator.cancelMigration(); return; }
        }
        if (!coordinator.stale() && ImGui.button(tr("retry"))) coordinator.retry();
    }

    private void importDesign() {
        if (sourcePath == null) sourcePath = new ImString(2048);
        BridgeUi.wrap(tr("origin_hint"));
        if (ImGui.inputText(tr("origin_path"), sourcePath)) importError = false;
        if (ImGui.button(tr("import"))) {
            try {
                coordinator.importFrom(sourcePath.get().strip());
                releasePanel();
            } catch (IOException | IllegalArgumentException error) {
                importError = true;
            }
        }
        if (importError) BridgeUi.wrap(tr("import_error"));
    }

    @Override
    public synchronized void render() {
        if (events == null) return;
        Identity target = current();
        if (!Objects.equals(target, coordinator.target())) open(target, Reason.CONTEXT);
        if (checkPreviousBuild) {
            BridgeUi.wrap(tr("audit"));
            if (ImGui.button(tr("ack") + "###bridgeRecoveryAck")) checkPreviousBuild = false;
        }
        if (discarded) {
            BridgeUi.wrap(tr("discarded"));
            if (ImGui.button(tr("ack"))) discarded = false;
        }
        if (target == null) {
            BridgeUi.wrap(tr("no_project"));
            return;
        }
        if (coordinator.cause() != null) recovery();
        if (coordinator.active() == null) return;
        if (displayed != coordinator.active()) {
            displayed = coordinator.active();
            panel = new BridgePanel(displayed, ctx());
        }
        if (coordinator.canImport() && !panel.hasPendingEdits()) {
            PluginSectionCard.render("##br_recover", tr("recover"), null,
                PluginSectionCard.SectionTone.NEUTRAL, false, this::importDesign);
        }
        if (panel != null) panel.render();
    }
}
