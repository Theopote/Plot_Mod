package com.plot.plugin.bridge;

import com.google.gson.*;
import com.plot.core.persistence.AtomicFileWriter;
import com.plot.core.persistence.BackupManager;
import com.google.gson.stream.JsonReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Objects;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;

/** A file is writable only after a successful read and while its contents are unchanged. */
public final class BridgeStore {
    private static final Logger LOG = LoggerFactory.getLogger("Plot/BridgeStore");
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls()
        .setStrictness(Strictness.STRICT).create();
    private final Path file;
    private String previous;
    private boolean writable;
    private boolean recoveredFromBackup;

    public BridgeStore(Path directory, String projectId, String projectPath) {
        this(directory, new BridgeSession.Identity(projectId, projectPath));
    }

    BridgeStore(Path directory, BridgeSession.Identity key) {
        String identity = key.id() + "\0" + (key.temporary() ? "" : key.path());
        Path folder = key.temporary() ? directory.resolve("drafts") : directory;
        file = folder.resolve(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)) + ".json");
    }

    boolean exists() {
        return previous != null;
    }

    Path file() {
        return file;
    }

    /** True when the last {@link #load()} restored project data from {@code *.bak}. */
    boolean recoveredFromBackup() {
        return recoveredFromBackup;
    }

    private String read() throws IOException {
        return Files.notExists(file) ? null : Files.readString(file);
    }

    public BridgeProject load() throws IOException {
        writable = false;
        recoveredFromBackup = false;
        previous = read();
        if (previous == null) {
            writable = true;
            return BridgeProject.empty();
        }
        try {
            BridgeProject result = decode(previous);
            writable = true;
            return result;
        } catch (IOException primary) {
            BridgeProject recovered = recoverFromBackup(primary);
            writable = true;
            return recovered;
        }
    }

    /**
     * Quarantine the corrupt primary file and reinstate the last {@code .bak} snapshot.
     * Matches road M-01: backups are written on save, and must also be readable on load failure.
     */
    private BridgeProject recoverFromBackup(IOException primary) throws IOException {
        Path backup = Path.of(file.toString() + BackupManager.BACKUP_SUFFIX);
        if (!Files.isRegularFile(backup)) {
            throw primary;
        }
        String bak;
        BridgeProject recovered;
        try {
            bak = Files.readString(backup);
            recovered = decode(bak);
        } catch (RuntimeException | IOException backupFailure) {
            throw primary;
        }
        Path quarantine = uniqueSibling(file.getFileName() + ".corrupt");
        Files.move(file, quarantine, StandardCopyOption.REPLACE_EXISTING);
        AtomicFileWriter.write(file, bak, new AtomicFileWriter.Options(false, false, null));
        previous = bak;
        recoveredFromBackup = true;
        LOG.warn("Recovered bridge data from {} after corrupt {}; quarantined to {}",
            backup.getFileName(), file.getFileName(), quarantine.getFileName());
        return recovered;
    }

    private Path uniqueSibling(String baseName) {
        Path candidate = file.resolveSibling(baseName);
        int suffix = 1;
        while (Files.exists(candidate)) {
            candidate = file.resolveSibling(baseName + "-" + suffix++);
        }
        return candidate;
    }

    // JsonElement silently keeps the last duplicate field. Reject ambiguous schema/role values first.
    private static void checkKeys(JsonReader reader, int depth) throws IOException {
        if (depth > 16) throw new IOException("Unexpected nesting in bridge data");
        switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                var fields = new HashSet<String>();
                while (reader.hasNext()) {
                    if (!fields.add(reader.nextName())) throw new IOException("Duplicate bridge field");
                    checkKeys(reader, depth + 1);
                }
                reader.endObject();
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                while (reader.hasNext()) checkKeys(reader, depth + 1);
                reader.endArray();
            }
            default -> reader.skipValue();
        }
    }

    // Keep v1 slab sections byte-shape compatible, including explicit null draft alignments.
    private static JsonElement encode(BridgeProject project) {
        JsonElement tree = JSON.toJsonTree(project);
        for (JsonElement design : tree.getAsJsonObject().getAsJsonArray("bridges")) {
            var source = design.getAsJsonObject().get("source");
            if (source.isJsonNull()) design.getAsJsonObject().remove("source");
            else {
                if (source.getAsJsonObject().getAsJsonArray("via").isEmpty()) source.getAsJsonObject().remove("via");
                var bands = source.getAsJsonObject().getAsJsonObject("bands");
                if (bands.get("rasterCenter").isJsonNull()) bands.remove("rasterCenter");
                if (bands.get("palette").isJsonNull()) bands.remove("palette");
                else {
                    var palette = bands.getAsJsonObject("palette");
                    if (palette.get("accent").isJsonNull()) palette.remove("accent");
                }
            }
            if (design.getAsJsonObject().get("spans").isJsonNull()) design.getAsJsonObject().remove("spans");
            if (design.getAsJsonObject().get("profile").isJsonNull()) design.getAsJsonObject().remove("profile");
            JsonElement alignment = design.getAsJsonObject().get("alignment");
            if (alignment != null && alignment.isJsonObject()) {
                var path = alignment.getAsJsonObject();
                if (path.has("shape") && path.get("shape").isJsonNull()) path.remove("shape");
            }
            JsonObject section = design.getAsJsonObject().getAsJsonObject("section");
            if (section.has("decor") && section.get("decor").isJsonNull()) section.remove("decor");
            else if (section.has("decor") && section.get("decor").isJsonObject()) {
                JsonObject dec = section.getAsJsonObject("decor");
                if (dec.has("lightMaterial") && (dec.get("lightMaterial").isJsonNull()
                        || dec.get("lightMaterial").getAsString().isBlank()))
                    dec.remove("lightMaterial");
            }
            if (section.get("cover").isJsonNull()) section.remove("cover");
            if (section.get("trestle").isJsonNull()) section.remove("trestle");
            if (section.get("stay").isJsonNull()) section.remove("stay");
            else if (section.getAsJsonObject("stay").get("suspension").isJsonNull())
                section.getAsJsonObject("stay").remove("suspension");
            if (section.get("truss").isJsonNull()) section.remove("truss");
            if (section.get("frame").isJsonNull()) section.remove("frame");
            if (section.get("arch").isJsonNull()) section.remove("arch");
            if (section.get("support").isJsonNull()) section.remove("support");
            else if (section.get("support").isJsonObject()) {
                JsonObject support = section.getAsJsonObject("support");
                if (support.has("allowWater") && !support.get("allowWater").getAsBoolean())
                    support.remove("allowWater");
            }
            if (section.has("abutment") && section.get("abutment").isJsonNull()) section.remove("abutment");
            else if (section.has("abutment") && section.get("abutment").isJsonObject()) {
                JsonObject abut = section.getAsJsonObject("abutment");
                if (abut.has("wing") && abut.get("wing").isJsonNull()) abut.remove("wing");
                if (abut.has("step") && abut.get("step").isJsonNull()) abut.remove("step");
            }
            if (section.has("approach") && section.get("approach").isJsonNull()) section.remove("approach");
            else if (section.has("approach") && section.get("approach").isJsonObject()) {
                JsonObject ap = section.getAsJsonObject("approach");
                if (ap.has("width") && ap.get("width").isJsonNull()) ap.remove("width");
                if (ap.has("targetElevation") && ap.get("targetElevation").isJsonNull())
                    ap.remove("targetElevation");
                if (ap.has("surfaceMaterial") && (ap.get("surfaceMaterial").isJsonNull()
                    || ap.get("surfaceMaterial").getAsString().isBlank())) ap.remove("surfaceMaterial");
                if (ap.has("fillMaterial") && (ap.get("fillMaterial").isJsonNull()
                    || ap.get("fillMaterial").getAsString().isBlank())) ap.remove("fillMaterial");
                // Default paveSurface=true omitted for old-JSON round-trip.
                if (ap.has("paveSurface") && ap.get("paveSurface").getAsBoolean()) ap.remove("paveSurface");
                // Default allowExcavation=false omitted for old-JSON round-trip.
                if (ap.has("allowExcavation") && !ap.get("allowExcavation").getAsBoolean())
                    ap.remove("allowExcavation");
            }
            if (section.has("crossSection") && section.get("crossSection").isJsonNull()) section.remove("crossSection");
            if (section.has("crossSection")) {
                var cross = section.getAsJsonObject("crossSection");
                for (String side : java.util.List.of("leftRailing", "rightRailing", "lights"))
                    if (cross.has(side) && cross.get(side).isJsonNull()) cross.remove(side);
                if (cross.has("lights") && cross.get("lights").isJsonObject()) {
                    var lights = cross.getAsJsonObject("lights");
                    if (lights.has("material") && (lights.get("material").isJsonNull()
                            || lights.get("material").getAsString().isBlank()))
                        lights.remove("material");
                }
            }
            if (section.get("box").isJsonNull()) section.remove("box");
            if (section.get("twin").isJsonNull()) section.remove("twin");
        }
        return tree;
    }

    private BridgeProject decode(String text) throws IOException {
        try (var reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            checkKeys(reader, 0);
            JsonElement tree = JSON.fromJson(text, JsonElement.class);
            BridgeProject result = JSON.fromJson(tree, BridgeProject.class);
            if (result == null || !encode(result).equals(tree)) {
                throw new JsonParseException("invalid schema v1");
            }
            return result;
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid or unsupported bridge data: " + file, invalid);
        }
    }

    void verifyUnchanged() throws IOException {
        if (!writable || !Objects.equals(previous, read())) {
            throw new IOException("Bridge data protected or modified: " + file);
        }
    }

    public void save(BridgeProject project) throws IOException {
        Path lockPath = file.resolveSibling(file.getFileName() + ".lock");
        if (lockPath.getParent() != null) Files.createDirectories(lockPath.getParent());
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Bridge data busy: " + file);
            verifyUnchanged();
            String content = JSON.toJson(encode(Objects.requireNonNull(project)));
            Path temp = file.resolveSibling(file.getFileName() + AtomicFileWriter.TEMP_SUFFIX);
            // Orphaned regular-file .tmp from a crashed write must not permanently block saves.
            // A .tmp directory (or other non-file) still blocks — callers must clear it manually.
            if (Files.exists(temp)) {
                if (!Files.isRegularFile(temp)) {
                    throw new IOException("Existing staging file: " + temp);
                }
                try {
                    Files.delete(temp);
                    LOG.warn("Removed orphaned bridge staging file: {}", temp);
                } catch (IOException failure) {
                    throw new IOException("Existing staging file: " + temp, failure);
                }
            }
            AtomicFileWriter.write(file, content, new AtomicFileWriter.Options(true, false, staged -> {
                if (!project.equals(decode(staged))) throw new IOException("Invalid bridge snapshot");
                verifyUnchanged();
            }));
            if (!content.equals(read())) throw new IOException("Cannot confirm bridge write: " + file);
            previous = content;
        } catch (OverlappingFileLockException busy) {
            throw new IOException("Bridge data busy: " + file, busy);
        }
    }

    void retireDraft() throws IOException {
        verifyUnchanged();
        if (previous != null) Files.delete(file);
        writable = false;
    }
}
