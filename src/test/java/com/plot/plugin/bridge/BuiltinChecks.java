package com.plot.plugin.bridge;

import com.plot.plugin.*;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.project.ProjectLoadedEvent;
import com.plot.infrastructure.event.project.ProjectSavedEvent;
import java.util.HashSet;
import java.util.List;

final class BuiltinChecks {
    public static void main(String[] args) throws Exception {
        var ids = new HashSet<String>();
        for (Plugin plugin : List.of(new EarthworkPlugin(), new RoadSystemPlugin(), new BuildingPlugin(),
                new PowerLinePlugin(), new PatternPlugin(), new BridgeDesignerPlugin())) {
            plugin.initialize();
            if (!ids.add(plugin.getId()) || plugin.isEnabled() || plugin.getIcon() == null
                    || plugin.getState() != com.plot.api.plugin.PluginState.INITIALIZED) {
                throw new AssertionError(plugin.getId());
            }
        }
        if (!ids.contains("bridge_designer")) throw new AssertionError(ids);
        System.out.println("Lazy initialization passed: " + ids);
        EventBus bus = EventBus.getInstance();
        var seen = new java.util.ArrayList<String>();
        try (var events = new BridgeProjectEvents(bus, change -> {
            if (!"id".equals(change.projectId())) throw new AssertionError(change);
            seen.add(change.path() + (change.kind() == BridgeProjectEvents.Kind.SAVE));
        })) {
            for (int i = 0; i < 3; i++) {
                events.start();
                events.start();
                bus.publish(new ProjectLoadedEvent("id", "A"));
                bus.publish(new ProjectSavedEvent("id", "B"));
                events.close();
                bus.publish(new ProjectLoadedEvent("id", "C"));
                bus.publish(new ProjectSavedEvent("id", "D"));
                if (!seen.equals(List.of("Afalse", "Btrue"))) throw new AssertionError(seen);
                seen.clear();
            }
        }
        System.out.println("Three subscription cycles passed");
    }
}
