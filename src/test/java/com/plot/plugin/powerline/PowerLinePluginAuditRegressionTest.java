package com.plot.plugin.powerline;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.api.world.WorldViewBounds;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.powerline.design.PoleDesignResolver;
import com.plot.plugin.powerline.model.PowerLineDesignProject;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 电力线路插件审计修复回归测试：
 * 覆盖路径拾取 Esc 快捷键拦截、生成管线全程复用冻结投影快照。
 */
class PowerLinePluginAuditRegressionTest {

    @Test
    void escapeShortcutListenerCancelsPathPickAndNotifiesStatus() {
        PowerLinePathPickSession session = new PowerLinePathPickSession();
        AtomicReference<String> status = new AtomicReference<>("");
        PowerLinePickEscapeShortcutListener listener =
            new PowerLinePickEscapeShortcutListener(session, null, status::set);

        assertFalse(listener.onShortcutTriggered("escape"), "未激活路径拾取时不应消费 Esc");

        session.begin();
        assertTrue(session.isActive());
        assertTrue(listener.onShortcutTriggered("escape"), "激活路径拾取时应消费 Esc");
        assertFalse(session.isActive());
        assertFalse(status.get().isEmpty(), "Esc 取消路径拾取后应通知状态栏更新");
    }

    @Test
    void generatorUsesFrozenProjectionConsistentlyForPolesAndConductors() {
        // 模拟实时坐标服务在 captureProjection 之后发生漂移（offsetX 突变 +500）
        AtomicInteger calls = new AtomicInteger(0);
        WorldViewBounds bounds = new WorldViewBounds(0, 800, 0, 600);
        WorldProjectionSnapshot frozenSnapshot = new WorldProjectionSnapshot(bounds, 100f, 1f, 800f, 600f);

        ICoordinateService driftingLiveCoords = new ICoordinateService() {
            @Override
            public Vec2d canvasToMinecraftWorld(Vec2d canvasPos) {
                // 若管线在 capture 之后误调实时坐标服务，会把导线偏移到 +5000 之外
                return new Vec2d(canvasPos.x + 5000.0, canvasPos.y);
            }

            @Override
            public WorldViewBounds getMinecraftWorldViewBounds() {
                return bounds;
            }

            @Override
            public WorldProjectionSnapshot captureProjection() {
                calls.incrementAndGet();
                return frozenSnapshot;
            }
        };

        IBlockProjectionService noOpProjection = new IBlockProjectionService() {
            @Override
            public String getBlockIdAt(BlockPos pos) {
                return "minecraft:air";
            }

            @Override
            public boolean setBlockAt(BlockPos pos, String blockId) {
                return true;
            }

            @Override
            public com.plot.api.world.PlacementReadiness checkWorldModificationReadiness() {
                return com.plot.api.world.PlacementReadiness.ok();
            }
        };

        PowerLineFootprint line = new PowerLineFootprint(List.of(
            new Vec2d(10, 10), new Vec2d(40, 10)));
        TerrainSampler flatTerrain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return 64;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return y <= 64;
            }
        };

        PowerLineGenerator generator = new PowerLineGenerator(driftingLiveCoords, noOpProjection);
        PowerLineGenerationResult result = generator.generate(
            line, flatTerrain, new PoleDesignResolver(new PowerLineDesignProject()));

        assertTrue(calls.get() >= 1);
        assertFalse(result.placementRecords.isEmpty(), "应成功生成电杆与导线");
        boolean anyDrifted = result.placementRecords.keySet().stream()
            .anyMatch(pos -> pos.getX() > 2000);
        assertFalse(anyDrifted, "导线/跳线不得误用实时漂移坐标，应与电杆共用冻结投影");
    }

    @Test
    void poleRoleOverrideAndBatchSpacingUpdateWorkCorrectly() {
        PowerLineFootprint lineA = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(60, 0)));
        PowerLineFootprint lineB = new PowerLineFootprint(List.of(new Vec2d(0, 20), new Vec2d(60, 20)));

        // 单杆角色快捷覆写与恢复自动角色
        PowerLineOverrideUtils.setRoleOverride(lineA, 30.0, com.plot.plugin.powerline.model.TowerRole.DEAD_END);
        var override = PowerLineOverrideUtils.findOverride(lineA, 30.0);
        assertNotNull(override);
        assertEquals(com.plot.plugin.powerline.model.TowerRole.DEAD_END, override.getRoleOverride());

        PowerLineOverrideUtils.setRoleOverride(lineA, 30.0, null);
        var cleared = PowerLineOverrideUtils.findOverride(lineA, 30.0);
        assertTrue(cleared == null || cleared.getRoleOverride() == null);

        // 批量间距密度预设应用到多条线路
        com.plot.plugin.powerline.ui.PowerLineUiPresets.applySpacing(
            lineA, com.plot.plugin.powerline.ui.PowerLineUiPresets.SpacingDensity.DENSE);
        com.plot.plugin.powerline.ui.PowerLineUiPresets.applySpacing(
            lineB, com.plot.plugin.powerline.ui.PowerLineUiPresets.SpacingDensity.DENSE);
        assertEquals(lineA.getMaxPoleSpacing(), lineB.getMaxPoleSpacing(), 1e-6);
    }

    @Test
    void presetSpacingLadderSagAndNewClassicPresetsAreValid() {
        // 1. 档距阶梯严格递增且重型塔高于经典塔
        var compact = com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.compactLattice();
        var classic = com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.classicLattice();
        var heavy = com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.heavyLattice();
        var mega = com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.megaLattice();
        var monster = com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.monsterPylon();
        assertTrue(compact.getSpacingProfile().preferred() < classic.getSpacingProfile().preferred());
        assertTrue(classic.getSpacingProfile().preferred() < heavy.getSpacingProfile().preferred());
        assertTrue(heavy.getSpacingProfile().preferred() < mega.getSpacingProfile().preferred());
        assertTrue(mega.getSpacingProfile().preferred() < monster.getSpacingProfile().preferred());
        assertTrue(
            com.plot.plugin.powerline.design.parametric.TowerParameterSet.heavyDefaults().height()
                > com.plot.plugin.powerline.design.parametric.TowerParameterSet.classicDefaults().height());

        // 2. 矮配电杆默认最大下垂不超过 5 格，避免电线触地撞头
        assertTrue(com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.abandoned().getMaxSagDepth() <= 5.0);
        assertTrue(com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.classicWood().getMaxSagDepth() <= 5.0);

        // 3. 现代高压玻璃塔已补齐避雷线
        var modernHvDesign = com.plot.plugin.powerline.style.PowerLineStylePreviewBinding.previewDesign(
            com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.modernHvGlass());
        assertNotNull(modernHvDesign);
        long groundCount = modernHvDesign.getAttachments().stream()
            .filter(a -> a.isEnabled() && a.getRole() == com.plot.plugin.powerline.design.AttachmentRole.TOP_WIRE)
            .count();
        assertTrue(groundCount >= 2, "现代高压玻璃塔应包含顶部避雷线");

        // 4. 智能铁塔 S/M/L 三档按合理跨距递增且高度递增
        var smallDesign = com.plot.plugin.powerline.design.family.TowerFamilyDesignPresets.latticeSuspensionSmall();
        var mediumDesign = com.plot.plugin.powerline.design.family.TowerFamilyDesignPresets.latticeSuspensionMedium();
        var tallDesign = com.plot.plugin.powerline.design.family.TowerFamilyDesignPresets.latticeSuspensionTall();
        assertTrue(smallDesign.totalHeight() < mediumDesign.totalHeight());
        assertTrue(mediumDesign.totalHeight() < tallDesign.totalHeight());

        // 5. 6 个新增经典预设均可解析预览设计并具有有效高度和挂点
        for (var preset : List.of(
                com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.deltaConcrete(),
                com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.hFrameConcrete(),
                com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.urbanMonopole(),
                com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.catheadTower(),
                com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.ganziTower(),
                com.plot.plugin.powerline.style.PowerLineStylePresetCatalog.riverCrossing())) {
            var design = com.plot.plugin.powerline.style.PowerLineStylePreviewBinding.previewDesign(preset);
            assertNotNull(design, "新预设应可解析预览设计: " + preset.getId());
            assertTrue(design.totalHeight() >= 10, "新预设高度应合理: " + preset.getId());
            assertTrue(design.hasEnabledAttachments(), "新预设应具备启用导线挂点: " + preset.getId());
        }
    }
}
