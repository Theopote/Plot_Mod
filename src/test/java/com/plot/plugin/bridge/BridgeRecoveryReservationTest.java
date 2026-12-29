package com.plot.plugin.bridge;

import com.plot.api.world.IBlockPlacementService.BlockWrite;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class BridgeRecoveryReservationTest {
    @TempDir Path directory;
    private final BridgePlacementPlan.Key key = SlabChecks.key(SlabChecks.BASE);
    private final BlockWrite first = new BlockWrite(new BlockPos(11, 60, 7), "minecraft:stone");
    private final BlockWrite second = new BlockWrite(new BlockPos(12, 60, 7), "minecraft:dirt");
    private final List<BlockWrite> writes = List.of(first, second);

    @Test void lockContentionAndDuplicateReleaseLeaveOtherClaimsIntact() throws Exception {
        var store = new BridgeRecovery(directory);
        var pending = store.prepare(key, "plan", "joint_BUILD", List.of(first), List.of(first));
        try (var channel = FileChannel.open(directory.resolve("joint.lock"), StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertEquals("busy", assertThrows(IllegalStateException.class, () ->
                store.prepare(key, "other", "joint_BUILD", List.of(second), List.of(second))).getMessage());
            assertThrows(IOException.class, () -> store.release(pending));
        }
        assertThrows(IllegalStateException.class, () -> store.check(key, writes));
        var other = store.prepare(key, "other", "joint_BUILD", List.of(second), List.of(second));
        store.release(pending);
        assertThrows(IOException.class, () -> store.release(pending));
        store.check(key, List.of(first));
        assertThrows(IllegalStateException.class, () -> store.check(key, List.of(second)));
        store.release(other);
        store.check(key, writes);
    }

    @Test void protectedScopeSurvivesRestartWithoutCreatingFictitiousWrites() throws Exception {
        var store = new BridgeRecovery(directory);
        var pending = store.prepare(key, "plan", "joint_UNDO", writes, List.of(first));
        var restart = new BridgeRecovery(directory);
        var saved = restart.read(directory.resolve(pending.operationId() + ".json"));
        assertEquals(List.of(first.pos()), saved.unconfirmedWrites().stream().map(BridgeRecovery.Change::position).toList());
        assertEquals("review_writes", assertThrows(IllegalStateException.class, () ->
            restart.prepare(key, "other", "construction", List.of(second), List.of(second))).getMessage());
        restart.release(pending);
        restart.check(key, writes);
    }

    @Test void incompleteOrDuplicateRequestCannotReserve() {
        var store = new BridgeRecovery(directory);
        for (var request : List.of(List.<BlockWrite>of(), List.of(second), List.of(first, first)))
            assertThrows(IllegalArgumentException.class, () ->
                store.prepare(key, "plan", "joint_BUILD", List.of(first), request));
        store.check(key, writes);
    }

    @Test void damagedEvidenceBlocksBothReadmissionAndRelease() throws Exception {
        var store = new BridgeRecovery(directory);
        var pending = store.prepare(key, "plan", "joint_BUILD", writes, writes);
        var path = directory.resolve(pending.operationId() + ".json");
        var original = Files.readString(path);
        for (var damaged : List.of(original.replace("\"x\":11,", ""),
                original.replace("\"x\":11", "\"x\":12"),
                original.replace("PENDING", "UNKNOWN"), original.replace("\"y\":60", "\"y\":null"))) {
            assertNotEquals(original, damaged);
            Files.writeString(path, damaged);
            assertEquals("journal_error", assertThrows(IllegalStateException.class,
                () -> new BridgeRecovery(directory).check(key, writes)).getMessage());
            assertThrows(IOException.class, () -> store.release(pending));
            assertEquals(damaged, Files.readString(path));
        }
    }
}
