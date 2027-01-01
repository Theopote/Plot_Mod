package com.plot.plugin.bridge;

import com.google.gson.*;
import com.plot.core.persistence.AtomicFileWriter;
import com.plot.plugin.bridge.BridgeProject.Section;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Local storage for user-saved custom bridge presets (custom_presets.json).
 * Kept strictly separate from BridgeProject.PRESETS so built-in catalog contracts remain untouched.
 * <p>
 * Load failures quarantine the in-memory store: saves/deletes are refused until the user
 * explicitly discards the corrupt file, so a later save cannot wipe recoverable data.
 */
public final class BridgeCustomPresets {
    private static final Logger LOG = LoggerFactory.getLogger("Plot/BridgeCustomPresets");
    public static final String ID_PREFIX = "custom.";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting()
        .setStrictness(Strictness.STRICT).create();

    public record Entry(String id, String name, Section section) {
        public Entry {
            if (id == null || !id.startsWith(ID_PREFIX)) throw new IllegalArgumentException("preset");
            if (name == null || name.isBlank()) throw new IllegalArgumentException("name");
            Objects.requireNonNull(section);
        }
    }

    private record StoreData(int schemaVersion, List<Entry> presets) {}

    private static Path defaultFile() {
        return Path.of("config", "plugins", "bridge_designer", "custom_presets.json")
            .toAbsolutePath().normalize();
    }

    private final Path file;
    private final List<Entry> entries = new ArrayList<>();
    private boolean loaded;
    /** True when the on-disk file existed but could not be parsed; blocks overwrite. */
    private boolean loadCorrupt;

    public BridgeCustomPresets() {
        this(defaultFile());
    }

    public BridgeCustomPresets(Path file) {
        this.file = Objects.requireNonNull(file);
    }

    public Path file() {
        return file;
    }

    public synchronized boolean isLoadCorrupt() {
        ensureLoaded();
        return loadCorrupt;
    }

    public synchronized List<Entry> all() {
        ensureLoaded();
        return List.copyOf(entries);
    }

    public synchronized Entry find(String id) {
        ensureLoaded();
        for (Entry e : entries) if (e.id().equals(id)) return e;
        return null;
    }

    public synchronized Entry save(String name, Section section) throws IOException {
        ensureLoaded();
        rejectIfCorrupt();
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("name");
        String id = ID_PREFIX + UUID.randomUUID();
        Entry entry = new Entry(id, trimmed, Objects.requireNonNull(section));
        entries.add(entry);
        try {
            persist();
        } catch (IOException failure) {
            entries.remove(entry);
            throw failure;
        }
        return entry;
    }

    public synchronized boolean delete(String id) throws IOException {
        ensureLoaded();
        rejectIfCorrupt();
        int index = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id().equals(id)) {
                index = i;
                break;
            }
        }
        if (index < 0) return false;
        Entry removed = entries.remove(index);
        try {
            persist();
        } catch (IOException failure) {
            entries.add(index, removed);
            throw failure;
        }
        return true;
    }

    /**
     * Quarantine the unreadable file (rename to {@code .corrupt}) and unlock an empty store
     * so the user can save new presets without destroying the original bytes.
     */
    public synchronized void discardCorruptFile() throws IOException {
        ensureLoaded();
        if (!loadCorrupt) return;
        if (Files.exists(file)) {
            Path quarantine = uniqueQuarantine();
            Files.move(file, quarantine);
            LOG.warn("Quarantined corrupt custom bridge presets to {}", quarantine);
        }
        entries.clear();
        loadCorrupt = false;
    }

    private Path uniqueQuarantine() {
        Path candidate = file.resolveSibling(file.getFileName() + ".corrupt");
        int suffix = 1;
        while (Files.exists(candidate)) {
            candidate = file.resolveSibling(file.getFileName() + ".corrupt-" + suffix++);
        }
        return candidate;
    }

    private void rejectIfCorrupt() throws IOException {
        if (loadCorrupt) throw new IOException("custom_presets_corrupt");
    }

    private void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        entries.clear();
        loadCorrupt = false;
        if (Files.notExists(file)) return;
        try {
            String raw = Files.readString(file);
            StoreData data = JSON.fromJson(raw, StoreData.class);
            if (data != null && data.schemaVersion() != 1) {
                throw new IOException("Unsupported custom preset schema");
            }
            if (data != null && data.presets() != null) {
                var ids = new HashSet<String>();
                for (Entry e : data.presets()) {
                    if (e == null || e.id() == null || !e.id().startsWith(ID_PREFIX)
                            || e.name() == null || e.name().isBlank() || e.section() == null) {
                        throw new IOException("Invalid custom preset entry");
                    }
                    if (!ids.add(e.id())) throw new IOException("Duplicate custom preset id");
                    entries.add(e);
                }
            }
        } catch (Exception e) {
            entries.clear();
            loadCorrupt = true;
            LOG.warn("Failed to load custom bridge presets from {}: {}", file, e.getMessage());
        }
    }

    private void persist() throws IOException {
        rejectIfCorrupt();
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        String content = JSON.toJson(new StoreData(1, List.copyOf(entries)));
        AtomicFileWriter.write(file, content, new AtomicFileWriter.Options(true, false, null));
    }
}
