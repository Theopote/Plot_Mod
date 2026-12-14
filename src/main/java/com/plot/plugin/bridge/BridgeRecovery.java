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
    private static final Gson JSON = new Gson();
    private final Path directory;
    private static final Set<Path> failed = new HashSet<>();

    record Change(int x, int y, int z, String before, String target) {
        BlockPos position() { return new BlockPos(x, y, z); }
    }

    record Entry(UUID operationId, String projectIdentity, String worldIdentity, String dimension,
                 String session, UUID bridgeId, String planHash, String operationType, String timestamp,
                 List<Change> confirmedWrites, List<Change> unconfirmedWrites, String recoveryStatus) {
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
            detached ? "DETACHED" : result.unconfirmedIndices().isEmpty() ? "INTERRUPTED" : "UNCONFIRMED");
        try {
            AtomicFileWriter.write(directory.resolve(entry.operationId() + ".json"), JSON.toJson(entry));
        } catch (IOException | RuntimeException error) {
            failed.add(directory);
            throw error;
        }
    }

    Entry read(Path path) throws IOException {
        try {
            Entry entry = JSON.fromJson(Files.readString(path), Entry.class);
            if (!path.getFileName().toString().equals(entry.operationId() + ".json")
                    || entry.confirmedWrites() == null || entry.unconfirmedWrites() == null
                    || entry.worldIdentity() == null || entry.dimension() == null
                    || entry.projectIdentity() == null || entry.bridgeId() == null
                    || entry.planHash() == null || entry.recoveryStatus() == null
                    || entry.operationType() == null || entry.timestamp() == null || entry.session() == null
                    || ("UNCONFIRMED".equals(entry.recoveryStatus()) && entry.unconfirmedWrites().isEmpty())
                    || entry.unconfirmedWrites().stream().anyMatch(w -> w == null || w.before() == null || w.target() == null)) throw new IOException("Invalid recovery entry");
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
                if (entry.sameWorld(key) && entry.unconfirmedWrites().stream()
                        .anyMatch(change -> positions.contains(change.position())))
                    throw new IllegalStateException("review_writes");
            }
        } catch (IOException error) {
            throw new IllegalStateException("journal_error", error);
        }
    }
}
