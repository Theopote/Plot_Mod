package com.plot.plugin.bridge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Bound to one Plot project. A failed write never publishes the candidate design. */
public final class BridgeSession {
    private final Path directory;
    private final String id;
    private final String path;
    private BridgeStore store;
    private BridgeProject project;

    public BridgeSession(Path directory, String id, String path) throws IOException {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("project");
        this.directory = directory;
        this.id = id;
        this.path = path;
        if (path == null || path.isBlank()) {
            project = BridgeProject.empty();
        } else {
            store = new BridgeStore(directory, id, path);
            project = store.load();
        }
    }

    public boolean matches(String projectId, String filePath) {
        return id.equals(projectId) && Objects.equals(path, filePath);
    }

    public boolean temporary() {
        return store == null;
    }

    public BridgeProject project() {
        return project;
    }

    public void commit(BridgeProject next) throws IOException {
        Objects.requireNonNull(next);
        if (store != null) store.save(next);
        project = next;
    }

    /** First save or Save As. Never replace a different existing design at the destination. */
    public BridgeSession savedAs(String projectId, String filePath) throws IOException {
        if (matches(projectId, filePath)) return this;
        BridgeSession next = new BridgeSession(directory, projectId, filePath);
        if (id.equals(projectId) && !next.temporary() && !project.bridges().isEmpty()) {
            if (next.store.exists() && !next.project.equals(project)) {
                throw new IOException("Bridge data already exists at destination");
            }
            next.commit(project);
        }
        return next;
    }
}
