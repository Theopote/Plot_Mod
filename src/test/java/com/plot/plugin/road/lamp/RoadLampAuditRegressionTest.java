package com.plot.plugin.road.lamp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadLampAuditRegressionTest {

    @TempDir
    Path tempDir;

    @Test
    void allExpandedBuiltInPresetsCompileCleanly() {
        assertTrue(RoadLampPresets.ALL.size() >= 13, "内置路灯预设应扩充至至少 13 套");
        for (var preset : RoadLampPresets.ALL) {
            List<RoadLampCompiler.Voxel> voxels = RoadLampCompiler.compile(preset.style());
            assertFalse(voxels.isEmpty(), preset.id() + " 编译结果不应为空");
            assertEquals(
                RoadLampCompiler.expectedHeadCount(preset.style()),
                RoadLampCompiler.compiledHeadCount(voxels),
                preset.id() + " 灯头数应与预期一致");
        }
    }

    @Test
    void materialSafetyRejectsPanesHazardsAndNormalizesValidIds() {
        assertFalse(RoadLampMaterialSafety.isAllowed("minecraft:glass_pane", RoadLampMaterialSafety.Slot.POLE));
        assertFalse(RoadLampMaterialSafety.isAllowed("minecraft:white_stained_glass_pane", RoadLampMaterialSafety.Slot.BEAM));
        assertFalse(RoadLampMaterialSafety.isAllowed("minecraft:tnt", RoadLampMaterialSafety.Slot.POLE));
        assertFalse(RoadLampMaterialSafety.isAllowed("minecraft:respawn_anchor", RoadLampMaterialSafety.Slot.TRIM));
        assertFalse(RoadLampMaterialSafety.isAllowed("minecraft:infested_stone_bricks", RoadLampMaterialSafety.Slot.POLE));
        assertFalse(RoadLampMaterialSafety.isAllowed("minecraft:sculk_catalyst", RoadLampMaterialSafety.Slot.BEAM));

        assertEquals(
            "minecraft:stone_bricks",
            RoadLampMaterialSafety.sanitize("STONE_BRICKS", RoadLampMaterialSafety.Slot.POLE, "minecraft:stone"));
    }

    @Test
    void jackOLanternEmitsFacingEastForRoadRotation() {
        String block = RoadLampStyle.Light.JACK_O_LANTERN.block(false);
        assertEquals("minecraft:jack_o_lantern[facing=east]", block);
    }

    @Test
    void libraryIsolatesSingleCorruptEntryInsteadOfWipingAll() throws Exception {
        Path file = tempDir.resolve("plot-road-lamps.json");
        RoadLampLibrary lib = new RoadLampLibrary(file);
        lib.save(null, RoadLampPresets.ALL.getFirst().style());
        String validJson = Files.readString(file);
        // 注入一条损坏的未知枚举记录，验证加载不会拖垮已有合法条目
        String mixed = validJson.substring(0, validJson.lastIndexOf(']'))
            + ", {\"id\":\"00000000-0000-0000-0000-000000000001\",\"style\":{\"name\":\"Broken\",\"height\":6,\"material\":\"UNKNOWN_MAT\"}}]";
        Files.writeString(file, mixed);

        var loaded = lib.load();
        assertEquals(1, loaded.size(), "单条损坏记录应被跳过而不丢弃其余合法预设");
    }
}
