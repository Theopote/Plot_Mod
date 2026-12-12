package com.plot.plugin;

import com.plot.core.model.Project;
import com.plot.plugin.bridge.BridgeProjectEvents;
import com.plot.plugin.bridge.BridgePanel;
import com.plot.plugin.bridge.BridgeSession;
import com.plot.ui.component.ExtensionPanelIcons;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Objects;

public final class BridgeDesignerPlugin extends Plugin {
    private BridgeSession session;
    private BridgePanel panel;
    private BridgeProjectEvents events;
    private boolean failed;

    public BridgeDesignerPlugin() {
        super("bridge_designer", "plugin.bridge.name", "plugin.bridge.desc", ExtensionPanelIcons.DEFAULT);
    }

    @Override
    public void onEnable() {
        try {
            events = new BridgeProjectEvents(ctx().events(), this::switchProject);
            events.start();
            Project current = ctx().appState().getCurrentProject();
            if (failed && session != null && current != null && session.temporary()) {
                open(current, true);
            } else if (session != null && current != null && session.matches(current.getId(), current.getFilePath())) {
                panel = new BridgePanel(session);
            } else {
                open(current, false);
            }
        } catch (RuntimeException failure) {
            onDisable();
            throw failure;
        }
    }

    private void switchProject(String path, boolean saved) {
        Project current = ctx().appState().getCurrentProject();
        if (current != null && Objects.equals(path, current.getFilePath())) open(current, saved);
    }

    private void open(Project current, boolean saved) {
        failed = false;
        if (saved && current != null && session != null && session.matches(current.getId(), current.getFilePath())) return;
        BridgeSession previous = session;
        panel = null;
        session = null;
        if (current == null) return;
        try {
            session = saved && previous != null
                ? previous.savedAs(current.getId(), current.getFilePath())
                : new BridgeSession(getDataFolder().toPath().resolve("projects"), current.getId(), current.getFilePath());
            panel = new BridgePanel(session);
        } catch (IOException | IllegalArgumentException error) {
            // Keep the in-memory draft available for a retry of the first Plot save.
            if (saved && previous != null && previous.temporary()) session = previous;
            failed = true;
            LoggerFactory.getLogger(BridgeDesignerPlugin.class).error("Bridge project unavailable", error);
        }
    }

    @Override
    public void onDisable() {
        if (events != null) events.close();
        events = null;
        panel = null;
        if (session != null && !session.temporary()) session = null;
    }

    @Override
    public void onDeactivate() {
        if (panel != null) panel.cancelDelete();
        super.onDeactivate();
    }

    @Override
    public void render() {
        Project current = ctx().appState().getCurrentProject();
        if (!failed && (current == null || session == null || !session.matches(current.getId(), current.getFilePath()))) {
            open(current, false);
        }
        if (panel != null) {
            panel.render();
        } else {
            ImGui.textWrapped(PlotI18n.tr(failed ? "plugin.bridge.load_error" : "plugin.bridge.no_project"));
            if (failed && current != null && ImGui.button(PlotI18n.tr("plugin.bridge.retry"))) {
                open(current, session != null && session.temporary());
            }
        }
    }
}
