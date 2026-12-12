package com.plot.plugin.bridge;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;

/** A file is writable only after a successful read and while its contents are unchanged. */
public final class BridgeStore {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls()
        .setStrictness(Strictness.STRICT).create();
    private final Path file;
    private String previous;
    private boolean writable;

    public BridgeStore(Path directory, String projectId, String projectPath) {
        if (projectId == null || projectId.isBlank() || projectPath == null || projectPath.isBlank()) {
            throw new IllegalArgumentException("project");
        }
        String identity = projectId + "\0" + Path.of(projectPath).toAbsolutePath().normalize();
        file = directory.resolve(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)) + ".json");
    }

    boolean exists() {
        return previous != null;
    }

    Path file() {
        return file;
    }

    private String read() throws IOException {
        return Files.notExists(file) ? null : Files.readString(file);
    }

    public BridgeProject load() throws IOException {
        writable = false;
        previous = read();
        BridgeProject result = BridgeProject.empty();
        if (previous != null) {
            try {
                JsonElement tree = JSON.fromJson(previous, JsonElement.class);
                result = JSON.fromJson(tree, BridgeProject.class);
                // Reject absent fields, unknown roles and implicit string/number conversions.
                if (result == null || !JSON.toJsonTree(result).equals(tree)) {
                    throw new JsonParseException("invalid schema v1");
                }
            } catch (RuntimeException invalid) {
                throw new IOException("Invalid or unsupported bridge data: " + file, invalid);
            }
        }
        writable = true;
        return result;
    }

    public void save(BridgeProject project) throws IOException {
        if (!writable || !java.util.Objects.equals(previous, read())) {
            throw new IOException("Bridge data protected or modified: " + file);
        }
        String content = JSON.toJson(java.util.Objects.requireNonNull(project));
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "bridge-", ".tmp");
        try {
            Files.writeString(tmp, content);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            previous = content;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
