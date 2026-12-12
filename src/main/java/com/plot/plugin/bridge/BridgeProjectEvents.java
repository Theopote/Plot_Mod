package com.plot.plugin.bridge;

import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.project.ProjectLoadedEvent;
import com.plot.infrastructure.event.project.ProjectSavedEvent;
import java.util.function.BiConsumer;

/** Only callbacks from the current enable cycle may change the bridge session. */
public final class BridgeProjectEvents implements AutoCloseable {
    private final EventBus bus;
    private final BiConsumer<String, Boolean> callback;
    private volatile Object owner;

    public BridgeProjectEvents(EventBus bus, BiConsumer<String, Boolean> callback) {
        this.bus = bus;
        this.callback = callback;
    }

    public void start() {
        if (owner != null) return;
        Object cycle = new Object();
        owner = cycle;
        bus.subscribe(cycle, ProjectLoadedEvent.class, event -> {
            if (owner == cycle && event instanceof ProjectLoadedEvent e) callback.accept(e.getFilePath(), false);
        });
        bus.subscribe(cycle, ProjectSavedEvent.class, event -> {
            if (owner == cycle && event instanceof ProjectSavedEvent e) callback.accept(e.getFilePath(), true);
        });
    }

    @Override
    public void close() {
        Object previous = owner;
        owner = null;
        if (previous != null) bus.unsubscribeOwner(previous);
    }
}
