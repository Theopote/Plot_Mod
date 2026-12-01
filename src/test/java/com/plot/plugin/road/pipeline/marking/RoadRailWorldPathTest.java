package com.plot.plugin.road.pipeline.marking;

import com.plot.api.geometry.Vec2d;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadRailWorldPathTest {

    @Test
    void orthogonalColumnsFillDiagonalCornerGap() {
        List<BlockPos> bridge = RoadRailWorldPath.orthogonalColumns(
            new BlockPos(0, 0, 0), new BlockPos(2, 0, 2));
        Set<Long> keys = new HashSet<>();
        for (BlockPos pos : bridge) {
            keys.add(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        }
        assertTrue(keys.contains(BlockPos.asLong(0, 0, 0)));
        assertTrue(keys.contains(BlockPos.asLong(2, 0, 2)));
        assertTrue(bridge.size() >= 4, "45° span of 2 must take at least 4 face-adjacent steps");
        for (int i = 1; i < bridge.size(); i++) {
            BlockPos a = bridge.get(i - 1);
            BlockPos b = bridge.get(i);
            int manhattan = Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ());
            assertEquals(1, manhattan, "adjacent ortho steps must be face-neighbors");
        }
    }

    @Test
    void orthogonalColumnsAreDirectionIndependent() {
        BlockPos a = new BlockPos(0, 0, 0);
        BlockPos b = new BlockPos(1, 0, 1);
        List<BlockPos> forward = RoadRailWorldPath.orthogonalColumns(a, b);
        List<BlockPos> reverse = new ArrayList<>(RoadRailWorldPath.orthogonalColumns(b, a));
        Collections.reverse(reverse);
        assertEquals(forward.size(), reverse.size());
        for (int i = 0; i < forward.size(); i++) {
            assertEquals(forward.get(i).getX(), reverse.get(i).getX());
            assertEquals(forward.get(i).getZ(), reverse.get(i).getZ());
        }
    }

    @Test
    void densifyCanvasPathUsesWorldColumnsNotCanvasInts() {
        java.util.function.Function<Vec2d, BlockPos> toBlock = point -> new BlockPos(
            (int) Math.round(point.x / 0.25),
            0,
            (int) Math.round(point.y / 0.25));
        List<Vec2d> canvas = List.of(new Vec2d(0, 0), new Vec2d(0.5, 0.5));
        List<Vec2d> dense = RoadRailWorldPath.densifyCanvasPathInWorldSpace(canvas, null, toBlock);
        List<BlockPos> expected = RoadRailWorldPath.orthogonalColumns(
            new BlockPos(0, 0, 0), new BlockPos(2, 0, 2));
        assertEquals(expected.size(), dense.size(), "returned path length must match expected ortho");
        for (int i = 0; i < dense.size(); i++) {
            BlockPos landed = toBlock.apply(dense.get(i));
            assertEquals(expected.get(i).getX(), landed.getX());
            assertEquals(expected.get(i).getZ(), landed.getZ());
            if (i > 0) {
                BlockPos prev = toBlock.apply(dense.get(i - 1));
                int manhattan = Math.abs(landed.getX() - prev.getX()) + Math.abs(landed.getZ() - prev.getZ());
                assertEquals(1, manhattan);
            }
        }
    }

    @Test
    void authoritativePlanPointDoesNotReuseForeignSample() {
        BlockPos mid = new BlockPos(1, 70, 0);
        Vec2d wrongSample = new Vec2d(2, 0);
        Vec2d fixed = RoadMarkingGenerator.authoritativePlanPoint(
            mid,
            wrongSample,
            point -> new BlockPos((int) Math.round(point.x), 0, (int) Math.round(point.y)),
            null);
        assertEquals(1, (int) Math.round(fixed.x));
        assertEquals(0, (int) Math.round(fixed.y));
    }

    @Test
    void canvasForWorldColumnRejectsUnresolvableTargets() {
        java.util.function.Function<Vec2d, BlockPos> broken = point -> new BlockPos(99, 0, 99);
        assertTrue(RoadRailWorldPath.canvasForWorldColumn(1, 2, null, broken).isEmpty());
    }
}
