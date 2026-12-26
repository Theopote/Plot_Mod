package com.plot.plugin.bridge;

import com.plot.core.command.Command;
import com.plot.core.command.CommandService;
import java.util.function.Supplier;

/** Client-thread reservation for a synchronous two-plan check. Never enters undo history. */
final class BridgeRoadWindow implements Command {
    private BridgeRoadWindow() {}

    static <T> T check(CommandService host, long expectedGeneration, Supplier<T> inspect) {
        if (host.generation() != expectedGeneration) throw new IllegalArgumentException("road_source");
        var ticket = new BridgeRoadWindow();
        host.reservePlacement(ticket);
        try {
            var result = inspect.get();
            if (host.generation() != expectedGeneration || host.isInTransaction())
                throw new IllegalArgumentException("road_source");
            return result;
        } finally {
            host.releasePlacement(ticket);
        }
    }

    @Override public boolean supportsHistoryJump() { return false; }
    @Override public void execute() { throw new UnsupportedOperationException(); }
    @Override public void undo() { throw new UnsupportedOperationException(); }
    @Override public void redo() { throw new UnsupportedOperationException(); }
    @Override public String getDescription() { return "Bridge road verification"; }
    @Override public String getDetailedDescription() { return getDescription(); }
}
