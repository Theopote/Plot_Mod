package com.plot.plugin.bridge;

import com.google.gson.Gson;
import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.api.world.IBlockPlacementService.ExecutionResult;
import com.plot.core.persistence.AtomicFileWriter;
import com.plot.plugin.bridge.BridgePlacementPlan.Key;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Evidence only. No method in this class can change the world or enqueue a write. */
final class BridgeRecovery {
    private static final Gson JSON = new com.google.gson.GsonBuilder()
        .setStrictness(com.google.gson.Strictness.STRICT).create();
    private final Path directory;
    private static final Set<Path> failed = java.util.concurrent.ConcurrentHashMap.newKeySet();

    record Change(int x, int y, int z, String before, String target) {
        BlockPos position() { return new BlockPos(x, y, z); }
    }

    record Protected(int x, int y, int z) {}

    record Entry(UUID operationId, String projectIdentity, String worldIdentity, String dimension,
                 String session, UUID bridgeId, String planHash, String operationType, String timestamp,
                 List<Change> confirmedWrites, List<Change> unconfirmedWrites, String recoveryStatus,
                 List<Protected> protectedPositions) {
        Entry {
            confirmedWrites = List.copyOf(confirmedWrites);
            unconfirmedWrites = List.copyOf(unconfirmedWrites);
            protectedPositions = protectedPositions == null ? List.of() : List.copyOf(protectedPositions);
        }
        boolean sameWorld(Key key) {
            // The connection epoch is deliberately not a durable world identifier.
            return dimension.equals(key.dimension()) && stable(worldIdentity).equals(stable(key.world()));
        }
        boolean belongsTo(Key key) {
            return sameWorld(key) && projectIdentity.equals(key.project()) && bridgeId.equals(key.bridge());
        }
    }

    BridgeRecovery(Path directory) { this.directory = directory.toAbsolutePath().normalize(); }

    private static String stable(String world) { return world.replaceFirst("#c[0-9]+$", ""); }

    // An interrupted process cannot tell which packets left the queue. Reserve every
    // requested position before launch; the empty baseline never authorizes restoration.
    Entry prepare(Key key, String hash, String operation, List<BlockWrite> scope, List<BlockWrite> writes) {
        try {
            Files.createDirectories(directory);
            try (var channel = java.nio.channels.FileChannel.open(directory.resolve("joint.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.tryLock()) {
                if (lock == null) throw new IllegalStateException("busy");
                if (writes.isEmpty()) throw new IllegalArgumentException("road_source");
                var covered = new HashSet<BlockPos>();
                for (var w : scope) covered.add(w.pos());
                for (var w : writes)
                    if (!covered.remove(w.pos()) || w.blockId() == null || w.blockId().isBlank())
                        throw new IllegalArgumentException("road_source");
                check(key, scope);
                var pending = writes.stream().map(w -> new Change(w.pos().getX(), w.pos().getY(),
                    w.pos().getZ(), "", w.blockId())).toList();
                // Reserve the rest of the scope without claiming those cells were dispatched.
                var protectedPositions = covered.stream().map(p -> new Protected(p.getX(), p.getY(), p.getZ())).toList();
                var entry = new Entry(UUID.randomUUID(), key.project(), key.world(), key.dimension(), key.session(),
                    key.bridge(), hash, operation, Instant.now().toString(), List.of(), pending, "PENDING", protectedPositions);
                var path = directory.resolve(entry.operationId() + ".json");
                AtomicFileWriter.write(path, JSON.toJson(entry));
                if (!entry.equals(read(path))) throw new IOException("Pending journal verification failed");
                return entry;
            }
        } catch (java.nio.channels.OverlappingFileLockException busy) {
            throw new IllegalStateException("busy", busy);
        } catch (IOException failure) {
            throw new IllegalStateException("journal_error", failure);
        }
    }

    void release(Entry pending) throws IOException {
        try (var channel = java.nio.channels.FileChannel.open(directory.resolve("joint.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Recovery directory busy");
            var path = directory.resolve(pending.operationId() + ".json");
            if (!"PENDING".equals(pending.recoveryStatus()) || !pending.equals(read(path)))
                throw new IOException("Pending journal changed");
            Files.delete(path);
        } catch (java.nio.channels.OverlappingFileLockException busy) {
            throw new IOException("Recovery directory busy", busy);
        }
    }

    private static List<Change> changes(List<Integer> indices, List<BlockWrite> writes, ExecutionResult result) {
        return indices.stream().map(i -> {
            BlockWrite w = writes.get(i);
            BlockPos p = w.pos();
            return new Change(p.getX(), p.getY(), p.getZ(), result.capturedBaselinesAtWriteTime().get(i), w.blockId());
        }).toList();
    }

    void save(Key key, String hash, String operation, List<BlockWrite> writes, ExecutionResult result,
              boolean detached) throws IOException {
        if (!detached && result.isFullSuccess()) return;
        var entry = new Entry(UUID.randomUUID(), key.project(), key.world(), key.dimension(), key.session(),
            key.bridge(), hash, operation, Instant.now().toString(),
            changes(result.successfulWriteIndices(), writes, result),
            changes(result.unconfirmedIndices(), writes, result),
            detached ? "DETACHED" : result.unconfirmedIndices().isEmpty() ? "INTERRUPTED" : "UNCONFIRMED", List.of());
        try {
            AtomicFileWriter.write(directory.resolve(entry.operationId() + ".json"), JSON.toJson(entry));
            failed.remove(directory);
        } catch (IOException | RuntimeException error) {
            failed.add(directory);
            throw error;
        }
    }

    static void clearFailure(Path directory) {
        if (directory != null) failed.remove(directory);
    }

    Entry read(Path path) throws IOException {
        try {
            var raw = com.google.gson.JsonParser.parseString(Files.readString(path)).getAsJsonObject();
            // A missing primitive coordinate would otherwise silently deserialize as zero.
            for (String list : List.of("confirmedWrites", "unconfirmedWrites", "protectedPositions")) {
                if (list.equals("protectedPositions") && !raw.has(list)) continue; // legacy journal
                for (var item : raw.getAsJsonArray(list)) {
                    var change = item.getAsJsonObject();
                    for (String axis : List.of("x", "y", "z")) {
                        var coordinate = change.getAsJsonPrimitive(axis);
                        if (!coordinate.isNumber()) throw new IOException("Invalid recovery coordinate");
                        Integer.parseInt(coordinate.getAsString());
                    }
                    if (list.equals("protectedPositions")) continue;
                    if (!change.getAsJsonPrimitive("before").isString()
                            || !change.getAsJsonPrimitive("target").isString())
                        throw new IOException("Invalid recovery state");
                }
            }
            Entry entry = JSON.fromJson(raw, Entry.class);
            if (!path.getFileName().toString().equals(entry.operationId() + ".json")
                    || entry.confirmedWrites() == null || entry.unconfirmedWrites() == null
                    || entry.worldIdentity() == null || entry.dimension() == null
                    || entry.projectIdentity() == null || entry.bridgeId() == null
                    || entry.planHash() == null || entry.recoveryStatus() == null
                    || entry.operationType() == null || entry.timestamp() == null || entry.session() == null
                    || (("UNCONFIRMED".equals(entry.recoveryStatus()) || "PENDING".equals(entry.recoveryStatus()))
                        && entry.unconfirmedWrites().isEmpty())
                    || entry.unconfirmedWrites().stream().anyMatch(w -> w == null || w.before() == null || w.target() == null)) throw new IOException("Invalid recovery entry");
            if (!Set.of("PENDING", "DETACHED", "INTERRUPTED", "UNCONFIRMED").contains(entry.recoveryStatus())
                    || entry.worldIdentity().isBlank() || entry.dimension().isBlank() || entry.projectIdentity().isBlank()
                    || ("PENDING".equals(entry.recoveryStatus()) && !entry.confirmedWrites().isEmpty())
                    || ("INTERRUPTED".equals(entry.recoveryStatus()) && !entry.unconfirmedWrites().isEmpty()))
                throw new IOException("Invalid recovery scope or status");
            var seen = new HashSet<BlockPos>();
            for (var p : entry.protectedPositions())
                if (!"PENDING".equals(entry.recoveryStatus()) || !seen.add(new BlockPos(p.x(), p.y(), p.z())))
                    throw new IOException("Invalid protected recovery position");
            for (var list : List.of(entry.confirmedWrites(), entry.unconfirmedWrites()))
                for (var change : list)
                    if (!seen.add(change.position()) || change.target().isBlank())
                        throw new IOException("Invalid recovery write");
            return entry;
        } catch (RuntimeException invalid) {
            throw new IOException("Unreadable recovery entry " + path, invalid);
        }
    }

    void check(Key key, List<BlockWrite> writes) {
        if (failed.contains(directory)) throw new IllegalStateException("journal_error");
        if (Files.notExists(directory)) return;
        Set<BlockPos> positions = new HashSet<>();
        for (var w : writes) positions.add(w.pos());
        try (var files = Files.newDirectoryStream(directory, "*.json")) {
            for (Path path : files) {
                Entry entry = read(path);
                // Changing project or bridge does not make a delayed packet safe.
                if (entry.sameWorld(key) && (entry.unconfirmedWrites().stream()
                        .anyMatch(change -> positions.contains(change.position()))
                        || entry.protectedPositions().stream().anyMatch(p -> positions.contains(new BlockPos(p.x(), p.y(), p.z())))))
                    throw new IllegalStateException("review_writes");
            }
        } catch (IOException error) {
            throw new IllegalStateException("journal_error", error);
        }
    }
}
