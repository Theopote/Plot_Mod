package com.plot.plugin;

import com.plot.core.model.Project;
import com.plot.plugin.bridge.BridgeCoordinator;
import com.plot.plugin.bridge.BridgePanel;
import com.plot.plugin.bridge.BridgeProjectEvents;
import com.plot.plugin.bridge.BridgeSession;
import com.plot.plugin.bridge.BridgeSession.Identity;
import com.plot.ui.component.ExtensionPanelIcons;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/** EventBus publishes synchronously. Serialize session transitions with render, never call ImGui in a callback. */
public final class BridgeDesignerPlugin extends Plugin {
    private BridgeCoordinator coordinator;
    private BridgeProjectEvents events;
    private BridgeSession displayed;
    private BridgePanel panel;
    private long cycle;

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
            open(current(), false);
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
        if (event.equals(current())) open(event, change.kind() == BridgeProjectEvents.Kind.SAVE);
    }

    private void open(Identity target, boolean saved) {
        if (target == null) coordinator.detach();
        else coordinator.open(target, saved);
        if (coordinator.cause() != null) {
            LoggerFactory.getLogger(BridgeDesignerPlugin.class).error("Bridge project {}", coordinator.failure(), coordinator.cause());
        }
        if (displayed != coordinator.active()) {
            displayed = null;
            panel = null;
        }
    }

    @Override
    public synchronized void onDisable() {
        cycle++;
        if (events != null) events.close();
        events = null;
        panel = null;
        displayed = null;
        if (coordinator != null) coordinator.detach();
    }

    @Override
    public synchronized void onDeactivate() {
        if (panel != null) panel.cancelDelete();
        super.onDeactivate();
    }

    @Override
    public synchronized void render() {
        if (events == null) return;
        Identity target = current();
        if (!Objects.equals(target, coordinator.target())) open(target, false);
        if (target == null) {
            ImGui.textWrapped(PlotI18n.tr("plugin.bridge.no_project"));
            return;
        }
        if (coordinator.cause() != null) {
            String key = switch (coordinator.failure()) {
                case LOAD_FAILED -> "load_error";
                case MIGRATION_FAILED -> "migration_error";
                case SAVE_FAILED -> "save_error";
            };
            ImGui.textWrapped(PlotI18n.tr("plugin.bridge." + key));
            if (ImGui.button(PlotI18n.tr("plugin.bridge.retry"))) open(target, coordinator.active() != null);
        }
        if (coordinator.active() == null) return;
        if (panel == null) {
            displayed = coordinator.active();
            panel = new BridgePanel(displayed);
        }
        panel.render();
    }
}
