package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSession.Failure;
import com.plot.plugin.bridge.BridgeSession.Identity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Access serialized by the plugin monitor. Pending destinations never expose their source as an editable session. */
public final class BridgeCoordinator {
    private final Path directory;
    private final Map<Identity, BridgeSession> pending = new HashMap<>();
    private Identity target;
    private BridgeSession active;
    private Failure failure;
    private IOException cause;

    public BridgeCoordinator(Path directory) {
        this.directory = directory;
    }

    public BridgeSession active() { return active; }
    public Identity target() { return target; }
    public IOException cause() { return cause; }
    public Failure failure() { return failure != null ? failure : active == null ? null : active.failure(); }

    public void detach() {
        active = null;
        target = null;
        failure = null;
        cause = null;
    }

    public void retry() {
        if (target != null && cause != null) open(target, active != null);
    }

    public void open(Identity next, boolean saved) {
        BridgeSession source = pending.get(next);
        if (saved && source == null && target != null && next.id().equals(target.id())) {
            source = active != null ? active : pending.get(target);
        }
        if (next.equals(target) && active != null && !saved) return;
        target = next;
        failure = null;
        cause = null;
        try {
            // A draft may have received its first Plot path while this plugin was disabled.
            if (source == null && !next.temporary()) {
                Identity draft = new Identity(next.id(), null);
                if (!Files.notExists(new BridgeStore(directory, draft).file())) {
                    source = new BridgeSession(directory, draft);
                }
            }
            if (source != null && !source.identity().equals(next) && !next.temporary()) {
                pending.put(next, source);
                active = source.savedAs(next.id(), next.path());
                pending.remove(next);
                // A first save to another path may have consumed the same draft.
                if (source.temporary()) pending.values().removeIf(BridgeSession::retired);
            } else if (source != null && source.identity().equals(next)) {
                source.savedAs(next.id(), next.path());
                active = source;
            } else {
                active = new BridgeSession(directory, next);
            }
        } catch (IOException error) {
            cause = error;
            failure = pending.containsKey(next) ? Failure.MIGRATION_FAILED
                : source != null ? Failure.SAVE_FAILED : Failure.LOAD_FAILED;
            if (failure != Failure.SAVE_FAILED) active = null;
        }
    }
}
