package com.plot.plugin.pattern;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.plugin.pattern.image.BlockColorMatcher;
import com.plot.plugin.pattern.image.ImagePatternRaster;
import com.plot.plugin.pattern.model.PatternBorderConfig;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.model.ProceduralPatternConfig;
import com.plot.plugin.pattern.pipeline.PatternBorderSampler;
import com.plot.plugin.pattern.pipeline.ProceduralPatternMaterialResolver;
import com.plot.plugin.pattern.space.PatternSample;
import com.plot.plugin.pattern.space.PatternSpace;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 图案生成器插件审计修复回归测试：
 * 覆盖边框世界距离换算、FRAME/SCATTER 偏移生效、超大图片分辨率保护、
 * RGB 缓存结果一致性、区域拾取 Esc 快捷键拦截。
 */
class PatternPluginAuditRegressionTest {

    @Test
    void borderSamplerMeasuresBorderWidthInProjectedWorldBlocks() {
        List<Vec2d> outer = List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10), new Vec2d(0, 10));
        PatternFootprint footprint = new PatternFootprint(outer);
        PatternBorderConfig border = footprint.getBorderConfig();
        border.setEnabled(true);
        border.setOuterBorder(true);
        border.setBorderWidth(2.0); // 2 blocks 宽

        // 采样点距左边界画布距离 1.5 单位
        PatternSample sample = new PatternSample(1.5, 5.0);

        // 1 canvas = 1 block -> 世界距离 1.5 <= 2.0 -> 属于边框
        assertTrue(PatternBorderSampler.shouldUseBorderMaterial(
            footprint, border, sample, SnapshotCoordinateService.uniformScale(1.0)));

        // 1 canvas = 2 blocks -> 世界距离 3.0 > 2.0 -> 不应属于边框
        assertFalse(PatternBorderSampler.shouldUseBorderMaterial(
            footprint, border, sample, SnapshotCoordinateService.uniformScale(2.0)),
            "2x 投影下画布距离 1.5 等于世界 3 格，不应落入 2 格边框");
    }

    @Test
    void frameAndScatterRespectConfiguredOffset() {
        List<Vec2d> outer = List.of(
            new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(20, 20), new Vec2d(0, 20));
        PatternFootprint footprint = new PatternFootprint(outer);
        PatternSpace space = PatternSpace.fromFootprint(footprint);

        // 1. FRAME 偏移生效
        ProceduralPatternConfig frameZero = new ProceduralPatternConfig();
        frameZero.setType(ProceduralPatternConfig.PatternType.FRAME);
        frameZero.setTileSize(2.0);
        frameZero.setMaterials(List.of("minecraft:stone", "minecraft:oak_planks"));
        frameZero.setOffset(new Vec2d(0.0, 0.0));

        ProceduralPatternConfig frameShifted = frameZero.copy();
        frameShifted.setOffset(new Vec2d(2.0, 0.0));

        int idxZero = ProceduralPatternMaterialResolver.resolveMaterialIndex(
            frameZero, 0.5, 10.0, space.regionCentroid(), space.seedKey(), space);
        int idxShifted = ProceduralPatternMaterialResolver.resolveMaterialIndex(
            frameShifted, 0.5, 10.0, space.regionCentroid(), space.seedKey(), space);
        assertNotEquals(idxZero, idxShifted, "FRAME 图案应响应 X/Z 偏移参数");

        // 2. SCATTER 偏移生效
        ProceduralPatternConfig scatterZero = new ProceduralPatternConfig();
        scatterZero.setType(ProceduralPatternConfig.PatternType.SCATTER);
        scatterZero.setTileSize(1.0);
        scatterZero.setMaterials(List.of("minecraft:stone", "minecraft:oak_planks", "minecraft:bricks", "minecraft:sandstone"));
        scatterZero.setOffset(new Vec2d(0.0, 0.0));

        ProceduralPatternConfig scatterShifted = scatterZero.copy();
        scatterShifted.setOffset(new Vec2d(7.0, 11.0));

        boolean anyDiff = false;
        for (int i = 0; i < 20; i++) {
            int a = ProceduralPatternMaterialResolver.resolveMaterialIndex(
                scatterZero, i + 0.5, 5.5, space.regionCentroid(), space.seedKey(), space);
            int b = ProceduralPatternMaterialResolver.resolveMaterialIndex(
                scatterShifted, i + 0.5, 5.5, space.regionCentroid(), space.seedKey(), space);
            if (a != b) {
                anyDiff = true;
                break;
            }
        }
        assertTrue(anyDiff, "SCATTER 图案应响应 X/Z 偏移参数");
    }

    @Test
    void imageRasterRejectsOversizedDimensionsAndMatcherCacheIsConsistent() {
        // 合法小图正常加载
        BufferedImage small = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        ImagePatternRaster raster = ImagePatternRaster.fromBufferedImage(small);
        assertEquals(4, raster.width());
        assertEquals(4, raster.height());

        // 超出 MAX_DIMENSION 的图片应抛出 IllegalArgumentException 而不是 OOM
        BufferedImage oversized = new BufferedImage(
            ImagePatternRaster.MAX_DIMENSION + 1, 1, BufferedImage.TYPE_INT_ARGB);
        assertThrows(IllegalArgumentException.class, () -> ImagePatternRaster.fromBufferedImage(oversized));

        // RGB 缓存多次查询结果一致
        BlockColorMatcher matcher = new BlockColorMatcher(List.of(
            "minecraft:white_concrete", "minecraft:black_concrete", "minecraft:red_concrete"));
        String first = matcher.nearestBlock(240, 20, 20);
        String second = matcher.nearestBlock(240, 20, 20);
        assertEquals("minecraft:red_concrete", first);
        assertEquals(first, second);
    }

    @Test
    void escapeShortcutListenerCancelsPatternPickAndNotifiesStatus() {
        PatternRegionPickSession session = new PatternRegionPickSession();
        AtomicReference<String> status = new AtomicReference<>("");
        PatternPickEscapeShortcutListener listener =
            new PatternPickEscapeShortcutListener(session, status::set);

        assertFalse(listener.onShortcutTriggered("escape"));

        session.begin();
        assertTrue(session.isActive());
        assertTrue(listener.onShortcutTriggered("escape"));
        assertFalse(session.isActive());
        assertFalse(status.get().isEmpty(), "Esc 取消图案区域拾取后应更新状态栏");
    }

    @Test
    void newPatternTypesAndBorderedPresetsWorkCorrectly() {
        var presets = com.plot.plugin.pattern.model.BuiltInPatternPresets.all();
        assertTrue(presets.size() >= 28, "内置预设应扩充至至少 28 套");
        long borderedCount = presets.stream()
            .filter(p -> p.getBorderConfig().isEnabled())
            .count();
        assertTrue(borderedCount >= 6, "应包含多套带边框广场预设");

        // 新图案类型（BASKETWEAVE / COMPASS_ROSE / TARTAN）均产生多材质分布
        for (var type : List.of(
                ProceduralPatternConfig.PatternType.BASKETWEAVE,
                ProceduralPatternConfig.PatternType.COMPASS_ROSE,
                ProceduralPatternConfig.PatternType.TARTAN)) {
            ProceduralPatternConfig cfg = new ProceduralPatternConfig();
            cfg.setType(type);
            cfg.setTileSize(2.0);
            cfg.setMaterials(List.of("a", "b", "c"));
            java.util.Set<Integer> seen = new java.util.HashSet<>();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    seen.add(ProceduralPatternMaterialResolver.resolveMaterialIndex(
                        cfg, x + 0.5, z + 0.5, new Vec2d(8, 8), "seed", null));
                }
            }
            assertTrue(seen.size() >= 2, type + " 应产生至少 2 种材质分区");
        }

        // 无边框内置预设不应清空用户已有边框
        PatternFootprint fp = new PatternFootprint(List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 10), new Vec2d(0, 10)));
        com.plot.plugin.pattern.model.PatternBorderConfig userBorder =
            new com.plot.plugin.pattern.model.PatternBorderConfig();
        userBorder.setEnabled(true);
        userBorder.setBorderMaterial("minecraft:gold_block");
        userBorder.setBorderWidth(2.0);
        fp.setBorderConfig(userBorder);

        presets.stream()
            .filter(p -> "builtin:checkerboard_classic".equals(p.getId()))
            .findFirst().orElseThrow()
            .applyToFootprint(fp);
        assertTrue(fp.getBorderConfig().isEnabled(), "应用无边框内置预设时应保留用户原有边框");
        assertEquals("minecraft:gold_block", fp.getBorderConfig().getBorderMaterial());
    }

    @Test
    void imageUpgradeSupportsExpandedPaletteCoverRotationAndDithering() {
        List<String> safe = com.plot.core.material.BlockColorRegistry.pavingSafeBlockIds();
        assertTrue(safe.contains("minecraft:light_gray_concrete"), "铺装色板应包含浅灰混凝土");
        assertTrue(safe.contains("minecraft:white_terracotta"), "铺装色板应包含染色陶瓦");
        assertTrue(safe.size() >= 80, "扩展铺装色板应包含 80+ 方块");
        assertEquals(16, com.plot.core.material.BlockColorRegistry.pavingPaletteByCategory("concrete").size());

        // 2x2 象限彩色测试图：左上红、右上绿、左下蓝、右下白
        BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFFFF0000);
        img.setRGB(1, 0, 0xFF00FF00);
        img.setRGB(0, 1, 0xFF0000FF);
        img.setRGB(1, 1, 0xFFFFFFFF);
        ImagePatternRaster raster = ImagePatternRaster.fromBufferedImage(img);
        BlockColorMatcher matcher = new BlockColorMatcher(List.of(
            "minecraft:red_concrete", "minecraft:lime_concrete",
            "minecraft:blue_concrete", "minecraft:white_concrete"));

        com.plot.plugin.pattern.model.ImagePatternConfig cfg =
            new com.plot.plugin.pattern.model.ImagePatternConfig();
        cfg.setImagePath("test.png");
        cfg.setImageWidth(2);
        cfg.setImageHeight(2);
        cfg.setFitMode(com.plot.plugin.pattern.model.ImagePatternConfig.FitMode.COVER);
        var bounds = new com.plot.core.geometry.PolygonRegionUtils.RectBounds(0, 4, 0, 4);

        String topLeft0 = com.plot.plugin.pattern.image.ImagePatternResolver.resolveBlockId(
            cfg, raster, matcher, new Vec2d(0.5, 0.5), bounds);
        assertEquals("minecraft:red_concrete", topLeft0);

        // 水平翻转后左上角应变为右上角的绿色
        cfg.setFlipX(true);
        String topLeftFlipX = com.plot.plugin.pattern.image.ImagePatternResolver.resolveBlockId(
            cfg, raster, matcher, new Vec2d(0.5, 0.5), bounds);
        assertEquals("minecraft:lime_concrete", topLeftFlipX);

        // 启用 Bayer 抖动应稳定返回合法方块且不抛异常
        cfg.setFlipX(false);
        cfg.setRotationQuarterTurns(1);
        cfg.setDitheringEnabled(true);
        String rotatedDithered = com.plot.plugin.pattern.image.ImagePatternResolver.resolveBlockId(
            cfg, raster, matcher, new Vec2d(0.5, 0.5), bounds);
        assertNotNull(rotatedDithered);
    }
}
