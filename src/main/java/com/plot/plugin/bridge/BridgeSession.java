package com.plot.plugin.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Bound to one Plot identity. An unpublished edit never becomes the migration source. */
public final class BridgeSession {
    public record Identity(String id, String path) {
        public Identity {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("project");
            path = path == null || path.isBlank() ? null : Path.of(path).toAbsolutePath().normalize().toString();
        }

        public boolean temporary() { return path == null; }
    }

    public enum Failure { LOAD_FAILED, SAVE_FAILED, MIGRATION_FAILED }

    private final Path directory;
    private final Identity identity;
    private final BridgeStore store;
    private BridgeProject project;
    private Failure failure;

    public BridgeSession(Path directory, String id, String path) throws IOException {
        this(directory, new Identity(id, path));
    }

    BridgeSession(Path directory, Identity identity) throws IOException {
        this.directory = directory;
        this.identity = identity;
        store = new BridgeStore(directory, identity);
        project = store.load();
    }

    public boolean matches(String projectId, String filePath) {
        return identity.equals(new Identity(projectId, filePath));
    }

    BridgeRecovery recovery() { return new BridgeRecovery(directory.resolve("recovery")); }
    BridgeOwnership ownership(com.plot.api.world.RoadSectionView source) {
        return new BridgeOwnership(this, directory.resolve("ownership"), source);
    }
    public Identity identity() { return identity; }
    public boolean temporary() { return identity.temporary(); }
    public BridgeProject project() { return project; }
    boolean exists() { return store.exists(); }
    void verifySource() throws IOException { store.verifyUnchanged(); }
    public Failure failure() { return failure; }

    /** True when this session's store restored design data from {@code *.bak} on open. */
    public boolean recoveredFromBackup() {
        return store.recoveredFromBackup();
    }

    public void commit(BridgeProject next) throws IOException {
        try {
            store.save(Objects.requireNonNull(next));
            project = next;
            failure = null;
        } catch (IOException error) {
            failure = Failure.SAVE_FAILED;
            throw error;
        }
    }

    public BridgeSession savedAs(String projectId, String filePath) throws IOException {
        Identity target = new Identity(projectId, filePath);
        if (identity.equals(target)) {
            try {
                store.verifyUnchanged();
                failure = null;
                return this;
            } catch (IOException error) {
                failure = Failure.SAVE_FAILED;
                throw error;
            }
        }
        if (!identity.id().equals(target.id()) || target.temporary()) return new BridgeSession(directory, target);
        store.verifyUnchanged();
        BridgeSession next = new BridgeSession(directory, target);
        if (next.store.exists()) {
            if (!next.project.equals(project)) throw new IOException("Bridge destination conflict");
        } else {
            next.commit(project);
        }
        next.store.verifyUnchanged();
        if (temporary()) {
            store.retireDraft();
        }
        return next;
    }
}
