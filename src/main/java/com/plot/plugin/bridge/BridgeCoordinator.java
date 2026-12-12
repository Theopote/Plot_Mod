package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeSession.Failure;
import com.plot.plugin.bridge.BridgeSession.Identity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Serialized by the plugin monitor. A failed migration never exposes its source for target edits. */
public final class BridgeCoordinator {
    public enum Reason { ENABLE, CONTEXT, LOAD, SAVE, RETRY }

    private final Path directory;
    // A null snapshot means the source could not be decoded. Only an explicit refresh can replace it.
    private record Pending(Identity origin, BridgeSession snapshot) {}
    private final Map<Identity, Pending> pending = new HashMap<>();
    private final Map<Identity, Identity> cancelled = new HashMap<>();
    private Identity target;
    private BridgeSession active;
    private Failure failure;
    private IOException cause;
    private boolean stale;

    public BridgeCoordinator(Path directory) {
        this.directory = directory;
    }

    public BridgeSession active() { return active; }
    public Identity target() { return target; }
    // A successful edit can also recover a previously failed same-path save check.
    public IOException cause() { return active != null && active.failure() == null ? null : cause; }
    public Failure failure() { return active != null ? active.failure() : failure; }
    public boolean canImport() { return active != null && !target.temporary() && !active.exists(); }
    public boolean stale() { return stale; }
    public Identity pendingSource() {
        Pending entry = pending.get(target);
        return entry == null ? null : entry.origin();
    }

    public void detach() {
        active = null;
        target = null;
        clearError();
    }

    private void clearError() {
        failure = null;
        cause = null;
        stale = false;
    }

    public void retry() {
        if (target != null && cause() != null) open(target, Reason.RETRY);
    }

    public void open(Identity next, Reason reason) {
        open(next, reason, null);
    }

    /** savedFrom must be the host's actual preceding path, never inferred from the project UUID. */
    public void open(Identity next, Reason reason, Identity savedFrom) {
        if (reason == Reason.CONTEXT && next.equals(target)) return;
        BridgeSession prior = active;
        boolean same = next.equals(target);
        target = next;
        clearError();
        try {
            if (same && prior != null && (reason == Reason.SAVE || reason == Reason.RETRY)) {
                prior.savedAs(next.id(), next.path());
                return;
            }
            active = null;
            Pending entry = pending.get(next);
            if (entry != null) {
                if (entry.snapshot() == null) {
                    stale = true;
                    throw new IOException("Select the latest source after recovery");
                }
                migrate(entry.snapshot());
                return;
            }
            Identity origin = migrationOrigin(next, reason, savedFrom, prior);
            if (origin == null) {
                active = new BridgeSession(directory, next);
                return;
            }
            pending.put(next, new Pending(origin, null));
            stale = true;
            BridgeSession source = prior != null && prior.identity().equals(origin)
                ? prior : new BridgeSession(directory, origin);
            stale = false;
            migrate(source);
        } catch (IOException error) {
            cause = error;
            failure = pending.containsKey(next) ? Failure.MIGRATION_FAILED
                : active != null ? Failure.SAVE_FAILED : Failure.LOAD_FAILED;
        }
    }

    private Identity migrationOrigin(Identity next, Reason reason, Identity savedFrom, BridgeSession prior) {
        if (next.temporary()) return null;
        Identity draft = new Identity(next.id(), null);
        if (!draft.equals(cancelled.get(next)) && !Files.notExists(new BridgeStore(directory, draft).file())) {
            return draft;
        }
        if (savedFrom == null || savedFrom.temporary() || savedFrom.equals(next)
                || !next.id().equals(savedFrom.id()) || savedFrom.equals(cancelled.get(next))) return null;
        boolean firstEnable = reason == Reason.ENABLE && Files.notExists(new BridgeStore(directory, next).file());
        if (!firstEnable && reason != Reason.SAVE) return null;
        if (prior != null && prior.identity().equals(savedFrom) && prior.exists()) return savedFrom;
        return Files.notExists(new BridgeStore(directory, savedFrom).file()) ? null : savedFrom;
    }

    private void migrate(BridgeSession source) throws IOException {
        pending.put(target, new Pending(source.identity(), source));
        try {
            source.verifySource();
        } catch (IOException changed) {
            stale = true;
            throw changed;
        }
        active = source.savedAs(target.id(), target.path());
        pending.remove(target);
        cancelled.remove(target);
        if (source.temporary()) pending.values().removeIf(p -> p.origin().equals(source.identity()));
    }

    /** Explicit user action. Never upgrade a stale source during ordinary retry. */
    public void useLatest() {
        Identity origin = pendingSource();
        if (origin == null) return;
        clearError();
        stale = true;
        try {
            BridgeSession fresh = new BridgeSession(directory, origin);
            if (!fresh.exists()) throw new IOException("Source no longer exists");
            stale = false;
            migrate(fresh);
        } catch (IOException error) {
            cause = error;
            failure = Failure.MIGRATION_FAILED;
        }
    }

    /** Explicit recovery after the host has lost runtime provenance. Only a missing target is eligible. */
    public void importFrom(String path) throws IOException {
        if (!canImport()) throw new IOException("Target already has data");
        Identity origin = new Identity(target.id(), path);
        if (origin.temporary() || origin.equals(target)) throw new IOException("Invalid source");
        BridgeSession fresh = new BridgeSession(directory, origin);
        if (!fresh.exists()) throw new IOException("Source not found");
        clearError();
        active = null;
        try {
            migrate(fresh);
        } catch (IOException error) {
            cause = error;
            failure = Failure.MIGRATION_FAILED;
        }
    }

    public void cancelMigration() {
        Pending source = pending.remove(target);
        if (source == null) return;
        cancelled.put(target, source.origin());
        clearError();
        try {
            active = new BridgeSession(directory, target);
        } catch (IOException error) {
            cause = error;
            failure = Failure.LOAD_FAILED;
        }
    }
}
