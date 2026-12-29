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
 */
public final class BridgeCustomPresets {
    private static final Logger LOG = LoggerFactory.getLogger("Plot/BridgeCustomPresets");
    public static final String ID_PREFIX = "custom.";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    public record Entry(String id, String name, Section section) {
        public Entry {
            if (id == null || !id.startsWith(ID_PREFIX)) throw new IllegalArgumentException("preset");
            if (name == null || name.isBlank()) throw new IllegalArgumentException("name");
            Objects.requireNonNull(section);
        }
    }

    private record StoreData(int schemaVersion, List<Entry> presets) {}

    private static Path defaultFile() {
        return Path.of("config", "plugins", "bridge_designer", "custom_presets.json");
    }

    private final Path file;
    private final List<Entry> entries = new ArrayList<>();
    private boolean loaded;

    public BridgeCustomPresets() {
        this(defaultFile());
    }

    public BridgeCustomPresets(Path file) {
        this.file = Objects.requireNonNull(file);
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
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("name");
        String id = ID_PREFIX + UUID.randomUUID().toString().substring(0, 8);
        Entry entry = new Entry(id, trimmed, Objects.requireNonNull(section));
        entries.add(entry);
        persist();
        return entry;
    }

    public synchronized boolean delete(String id) throws IOException {
        ensureLoaded();
        boolean removed = entries.removeIf(e -> e.id().equals(id));
        if (removed) persist();
        return removed;
    }

    private void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        entries.clear();
        if (Files.notExists(file)) return;
        try {
            String raw = Files.readString(file);
            StoreData data = JSON.fromJson(raw, StoreData.class);
            if (data != null && data.presets() != null) {
                for (Entry e : data.presets()) {
                    if (e != null && e.id() != null && e.id().startsWith(ID_PREFIX)
                            && e.name() != null && !e.name().isBlank() && e.section() != null) {
                        entries.add(e);
                    }
                }
            }
        } catch (Exception e) {
            LOG.warn("Failed to load custom bridge presets from {}: {}", file, e.getMessage());
        }
    }

    private void persist() throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        String content = JSON.toJson(new StoreData(1, List.copyOf(entries)));
        AtomicFileWriter.write(file, content, new AtomicFileWriter.Options(true, false, null));
    }
}
