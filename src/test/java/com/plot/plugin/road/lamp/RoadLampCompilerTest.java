package com.plot.plugin.road.lamp;

import com.plot.core.block.BlockSpec;
import com.plot.core.block.BlockStateValidator;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoadLampCompilerTest {
    @Test
    void everyPresetCompilesToDistinctConnectedValidBlocks() {
        Set<Set<BlockPos>> shapes = new HashSet<>();
        for (var preset : RoadLampPresets.ALL) {
            var voxels = RoadLampCompiler.compile(preset.style());
            Set<BlockPos> positions = voxels.stream().map(RoadLampCompiler.Voxel::position).collect(Collectors.toSet());
            assertEquals(voxels.size(), positions.size(), preset.id());
            assertTrue(shapes.add(positions), preset.id());
            Set<BlockPos> reached = new HashSet<>();
            var queue = new java.util.ArrayDeque<BlockPos>();
            queue.add(BlockPos.ORIGIN);
            while (!queue.isEmpty()) {
                var pos = queue.remove();
                if (!reached.add(pos)) continue;
                for (var direction : net.minecraft.util.math.Direction.values()) {
                    if (positions.contains(pos.offset(direction))) queue.add(pos.offset(direction));
                }
            }
            assertEquals(positions, reached, preset.id());
            for (var voxel : voxels) {
                assertTrue(BlockStateValidator.isValid(BlockSpec.parse(voxel.block())), voxel.block());
            }
        }
        assertEquals(RoadLampPresets.ALL.size(), shapes.size());
    }

    @Test
    void stylesSavedBeforeTrimDetailsKeepTheirOriginalBlocks() {
        var detailed = RoadLampPresets.ALL.get(1).style();
        var legacy = new RoadLampStyle(detailed.name(), detailed.height(), detailed.material(),
            detailed.plinth(), detailed.levels());
        var gson = new com.google.gson.Gson();
        var oldJson = gson.toJsonTree(legacy).getAsJsonObject();
        oldJson.remove("detail");
        var restored = gson.fromJson(oldJson, RoadLampStyle.class);
        assertEquals(RoadLampStyle.Detail.NONE, restored.detail());
        assertEquals(RoadLampCompiler.compile(legacy), RoadLampCompiler.compile(restored));
        assertNotEquals(RoadLampCompiler.compile(detailed), RoadLampCompiler.compile(restored));
    }

    @Test
    void rotationKeepsElevationAndTurnsCantileverInward() {
        var local = RoadLampCompiler.compile(RoadLampPresets.ALL.get(1).style());
        var world = RoadLampCompiler.position(local, new BlockPos(10, 64, 20), 0, -1);
        for (int i = 0; i < local.size(); i++) {
            var p = local.get(i).position();
            assertEquals(new BlockPos(10 + p.getZ(), 64 + p.getY(), 20 - p.getX()), world.get(i).position());
            assertEquals(local.get(i).block(), world.get(i).block());
            assertEquals(local.get(i).levelIndex(), world.get(i).levelIndex());
        }
    }

    @Test
    void multiLevelHeadsCarryDistinctLevelIndices() {
        var style = new RoadLampStyle("分层", 14, RoadLampStyle.Material.METAL, false, java.util.List.of(
            new RoadLampStyle.Level(5, RoadLampStyle.Layout.TWIN, RoadLampStyle.Mount.TOP, 2, 1, RoadLampStyle.Light.LANTERN),
            new RoadLampStyle.Level(13, RoadLampStyle.Layout.OUTWARD, RoadLampStyle.Mount.CHAIN, 2, 2, RoadLampStyle.Light.LANTERN)));
        var voxels = RoadLampCompiler.compile(style);
        assertTrue(voxels.stream().anyMatch(v -> v.levelIndex() == 0));
        assertTrue(voxels.stream().anyMatch(v -> v.levelIndex() == 1));
        assertTrue(voxels.stream().anyMatch(v -> v.levelIndex() < 0));
        // 灯具体素必须挂在对应层上。
        assertTrue(voxels.stream()
            .filter(v -> v.block().contains("lantern"))
            .allMatch(v -> v.levelIndex() >= 0));
        assertEquals(RoadLampCompiler.expectedHeadCount(style), RoadLampCompiler.compiledHeadCount(voxels));
        assertEquals(3, RoadLampCompiler.compiledHeadCount(voxels));
    }

    @Test
    void lfb01InvalidSlabOverrideFallsBackBeforeCompile() {
        var overrides = RoadLampStyle.MaterialOverrides.NONE.withSlab("minecraft:stone");
        var style = new RoadLampStyle(
            "坏半砖", 8, RoadLampStyle.Material.METAL, false,
            java.util.List.of(new RoadLampStyle.Level(
                7, RoadLampStyle.Layout.SINGLE, RoadLampStyle.Mount.TOP, 1, 1, RoadLampStyle.Light.LANTERN)),
            RoadLampStyle.Detail.URBAN, overrides);
        var parts = style.resolvedMaterials();
        assertEquals(RoadLampStyle.Material.METAL.slabId(), parts.slab());
        assertFalse(parts.slabTop().startsWith("minecraft:stone["));
        for (var voxel : RoadLampCompiler.compile(style)) {
            assertTrue(BlockStateValidator.isValid(BlockSpec.parse(voxel.block())), voxel.block());
        }
    }

    @Test
    void lfb01GravityBeamOverrideFallsBack() {
        var overrides = RoadLampStyle.MaterialOverrides.NONE.withBeam("minecraft:sand");
        var style = new RoadLampStyle(
            "重力臂", 8, RoadLampStyle.Material.STONE, false,
            java.util.List.of(new RoadLampStyle.Level(
                7, RoadLampStyle.Layout.OUTWARD, RoadLampStyle.Mount.TOP, 2, 1, RoadLampStyle.Light.LANTERN)),
            RoadLampStyle.Detail.NONE, overrides);
        assertEquals(RoadLampStyle.Material.STONE.beamId(), style.resolvedMaterials().beam());
    }

    @Test
    void lfc04AirAndAnvilOverridesFallBack() {
        var airPole = new RoadLampStyle(
            "空气杆", 8, RoadLampStyle.Material.METAL, false,
            java.util.List.of(new RoadLampStyle.Level(
                7, RoadLampStyle.Layout.SINGLE, RoadLampStyle.Mount.TOP, 1, 1, RoadLampStyle.Light.LANTERN)),
            RoadLampStyle.Detail.NONE,
            RoadLampStyle.MaterialOverrides.NONE.withPole("minecraft:air"));
        assertEquals(RoadLampStyle.Material.METAL.poleId(), airPole.resolvedMaterials().pole());

        var anvilBeam = new RoadLampStyle(
            "铁砧臂", 8, RoadLampStyle.Material.STONE, false,
            java.util.List.of(new RoadLampStyle.Level(
                7, RoadLampStyle.Layout.OUTWARD, RoadLampStyle.Mount.TOP, 2, 1, RoadLampStyle.Light.LANTERN)),
            RoadLampStyle.Detail.NONE,
            RoadLampStyle.MaterialOverrides.NONE.withBeam("minecraft:anvil"));
        assertEquals(RoadLampStyle.Material.STONE.beamId(), anvilBeam.resolvedMaterials().beam());

        assertFalse(RoadLampMaterialSafety.isAllowed("minecraft:water", RoadLampMaterialSafety.Slot.POLE));
        assertTrue(RoadLampMaterialSafety.isAllowed(
            RoadLampStyle.Material.METAL.poleId(), RoadLampMaterialSafety.Slot.POLE));
    }

    @Test
    void lfc05GlowingBeamIsNotCountedAsFixture() {
        assertTrue(RoadLampMaterialSafety.isAllowed(
            "minecraft:sea_lantern", RoadLampMaterialSafety.Slot.BEAM));
        var overrides = RoadLampStyle.MaterialOverrides.NONE.withBeam("minecraft:sea_lantern");
        var style = new RoadLampStyle(
            "发光臂", 8, RoadLampStyle.Material.METAL, false,
            java.util.List.of(new RoadLampStyle.Level(
                7, RoadLampStyle.Layout.OUTWARD, RoadLampStyle.Mount.TOP, 3, 1, RoadLampStyle.Light.LANTERN)),
            RoadLampStyle.Detail.NONE, overrides);
        assertEquals("minecraft:sea_lantern", style.resolvedMaterials().beam());
        var voxels = RoadLampCompiler.compile(style);
        assertEquals(1, RoadLampCompiler.expectedHeadCount(style));
        assertEquals(1, RoadLampCompiler.compiledHeadCount(voxels));
        long glowingArms = voxels.stream()
            .filter(v -> !v.fixture() && v.block().contains("sea_lantern"))
            .count();
        assertTrue(glowingArms >= 1, "compiled voxels must retain glowing beam blocks");
        assertEquals(1, voxels.stream().filter(RoadLampCompiler.Voxel::fixture).count());
    }

    @Test
    void lfd05GlassAllowedAndRailRejectedForStructuralSlots() {
        assertTrue(RoadLampMaterialSafety.isAllowed(
            "minecraft:glass", RoadLampMaterialSafety.Slot.POLE));
        assertTrue(RoadLampMaterialSafety.isAllowed(
            "minecraft:sea_lantern", RoadLampMaterialSafety.Slot.BEAM));
        assertFalse(RoadLampMaterialSafety.isAllowed(
            "minecraft:rail", RoadLampMaterialSafety.Slot.TRIM));
        assertFalse(RoadLampMaterialSafety.isAllowed(
            "minecraft:rail", RoadLampMaterialSafety.Slot.POLE));
        assertFalse(RoadLampMaterialSafety.isAllowed(
            "minecraft:ladder", RoadLampMaterialSafety.Slot.POLE));
        assertFalse(RoadLampMaterialSafety.isAllowed(
            "minecraft:ladder", RoadLampMaterialSafety.Slot.BEAM));
        assertFalse(RoadLampMaterialSafety.isAllowed(
            "minecraft:oak_door", RoadLampMaterialSafety.Slot.TRIM));
    }

    @Test
    void lfb02TripleLevelHeadCountMatchesCompile() {
        var style = new RoadLampStyle("三层", 18, RoadLampStyle.Material.COPPER, true, java.util.List.of(
            new RoadLampStyle.Level(5, RoadLampStyle.Layout.TWIN, RoadLampStyle.Mount.TOP, 2, 1, RoadLampStyle.Light.LANTERN),
            new RoadLampStyle.Level(11, RoadLampStyle.Layout.INWARD, RoadLampStyle.Mount.HOOD, 2, 1, RoadLampStyle.Light.SEA),
            new RoadLampStyle.Level(17, RoadLampStyle.Layout.CROSS, RoadLampStyle.Mount.CHAIN, 2, 2, RoadLampStyle.Light.LANTERN)));
        var voxels = RoadLampCompiler.compile(style);
        assertEquals(RoadLampCompiler.expectedHeadCount(style), RoadLampCompiler.compiledHeadCount(voxels));
        assertEquals(7, RoadLampCompiler.compiledHeadCount(voxels));
        Set<BlockPos> positions = voxels.stream().map(RoadLampCompiler.Voxel::position).collect(Collectors.toSet());
        assertEquals(voxels.size(), positions.size());
    }

    @Test
    void customLibraryRoundTripsMultipleLevelsAndPreservesNamedPresets(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var style = new RoadLampStyle("两层路灯", 14, RoadLampStyle.Material.WOOD, true, java.util.List.of(
            new RoadLampStyle.Level(5, RoadLampStyle.Layout.TWIN, RoadLampStyle.Mount.TOP, 2, 1, RoadLampStyle.Light.SEA),
            new RoadLampStyle.Level(13, RoadLampStyle.Layout.CROSS, RoadLampStyle.Mount.CHAIN, 3, 2, RoadLampStyle.Light.LANTERN)));
        var network = new com.plot.plugin.road.model.RoadNetwork();
        var road = network.createRoad("Saved design");
        var placement = new RoadLampPlacement(style, RoadLampPlacement.Sides.LEFT, 16, 0, 4, true, false);
        road.getCrossSection().getStreetFurniture().setRoadLampPlacement(placement);
        String savedProject = network.toJson();
        var file = dir.resolve("lamps.json");
        var library = new RoadLampLibrary(file);
        assertTrue(library.load().isEmpty());
        var entry = library.save(null, style).getFirst();
        assertEquals(style, entry.style());
        assertThrows(IllegalArgumentException.class, () -> library.save(null, style));
        assertEquals(java.util.List.of(entry), new RoadLampLibrary(file).load());
        var renamed = new RoadLampStyle("新名称", style.height(), style.material(), style.plinth(), style.levels());
        assertEquals(new RoadLampLibrary.Entry(entry.id(), renamed), library.save(entry.id(), renamed).getFirst());
        assertTrue(library.delete(entry.id()).isEmpty());
        assertTrue(new RoadLampLibrary(file).load().isEmpty());
        var restored = com.plot.plugin.road.model.RoadNetwork.fromJson(savedProject);
        assertEquals(placement, restored.getRoad(road.getId()).getCrossSection().getStreetFurniture().getRoadLampPlacement());
    }
}
