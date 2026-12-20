package com.plot.plugin.powerline;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.PlacementReadiness;
import com.plot.core.block.BlockSpec;
import com.plot.core.command.BlockRecord;
import com.plot.core.material.MaterialMix;
import com.plot.plugin.powerline.design.structure.BracingPattern;
import com.plot.plugin.powerline.design.structure.TowerArm;
import com.plot.plugin.powerline.design.structure.TowerArmShape;
import com.plot.plugin.powerline.design.structure.TowerArmSide;
import com.plot.plugin.powerline.design.structure.TowerBay;
import com.plot.plugin.powerline.design.structure.TowerStation;
import com.plot.plugin.powerline.design.structure.TowerStationDensifier;
import com.plot.plugin.powerline.design.structure.TowerStructureDesign;
import com.plot.plugin.powerline.design.structure.TowerStructurePresets;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.placement.PlacementCategory;
import com.plot.core.terrain.TerrainSampler;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TowerStructureGeneratorTest {

    @Test
    void generateSkipsPlacementOnValidationError() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 12, 2, 2));
        PowerLineGenerationResult result = generateStructure(structure);
        assertFalse(result.warnings.isEmpty());
        assertTrue(blocksWithMaterial(result, "minecraft:iron_bars").isEmpty());
    }

    @Test
    void twoStationsProduceFourLegMembers() {
        TowerStructureDesign structure = twoStationTower();
        PowerLineGenerationResult result = generateStructure(structure);

        Set<BlockPos> ironBars = blocksWithMaterial(result, "minecraft:iron_bars");
        assertTrue(ironBars.size() >= 4, "expected leg blocks, got " + ironBars.size());
    }

    @Test
    void generateDoesNotMutateInputStructure() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 6.0, 4.0));
        structure.addStation(new TowerStation("s1", 24, 4.0, 2.0));
        structure.addDecoration(com.plot.plugin.powerline.design.structure.TowerDecorationCatalog.antennaAtTop(24));
        structure.addBay(new TowerBay("s0", "s1"));
        TowerStructureDesign expected = structure.copy();

        generateStructure(structure);

        assertEquals(expected.toJson(), structure.toJson());
    }

    @Test
    void singleDiagonalDirectionAlternatesByPanelIndex() {
        assertFalse(TowerStructureGenerator.singleDiagonalReversed(2));
        assertTrue(TowerStructureGenerator.singleDiagonalReversed(1));
        assertTrue(TowerStructureGenerator.singleDiagonalReversed(3));
    }

    @Test
    void singleDiagonalAlternatesAcrossTwelveBlockDensifiedBay() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 4, 2));
        structure.addStation(new TowerStation("s1", 12, 4, 2));
        TowerBay bay = new TowerBay("s0", "s1");
        bay.setFrontBackBracing(BracingPattern.SINGLE_DIAGONAL);
        bay.setSideBracing(BracingPattern.NONE);
        bay.setHorizontalRing(false);
        structure.addBay(bay);

        List<TowerStation> panels = TowerStationDensifier.densifyForLegs(
            List.of(structure.findStation("s0"), structure.findStation("s1")));
        assertEquals(3, panels.size());
        assertEquals(0.0, panels.get(0).getHeight(), 1e-6);
        assertEquals(6.0, panels.get(1).getHeight(), 1e-6);
        assertEquals(12.0, panels.get(2).getHeight(), 1e-6);
        // height/4 启发式在此会得到两个偶数 panel → 同向 ////；panel index 1/2 必定交替。
        assertTrue(TowerStructureGenerator.singleDiagonalReversed(1));
        assertFalse(TowerStructureGenerator.singleDiagonalReversed(2));
    }

    @Test
    void horizontalRingCornerMergesIronBarConnections() {
        TowerStructureDesign structure = twoStationTower();
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(true);

        PowerLineGenerationResult result = generateStructure(structure);
        int ringY = 64 + 8;
        boolean foundMergedCorner = false;
        for (BlockRecord record : result.placementRecords.values()) {
            if (record.pos.getY() != ringY || !"minecraft:iron_bars".equals(record.baseBlockId())) {
                continue;
            }
            BlockSpec spec = record.newBlockSpec();
            int connections = 0;
            for (String axis : List.of("north", "south", "east", "west")) {
                if ("true".equals(spec.property(axis))) {
                    connections++;
                }
            }
            if (connections >= 2) {
                foundMergedCorner = true;
                break;
            }
        }
        assertTrue(foundMergedCorner, "ring corner should merge iron_bars connections from two segments");
    }

    @Test
    void densifiedStationsDoNotAddInteriorRings() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 5, 5));
        structure.addStation(new TowerStation("s1", 12, 5, 5));
        for (TowerBay bay : structure.getBays()) {
            bay.setFrontBackBracing(BracingPattern.NONE);
            bay.setSideBracing(BracingPattern.NONE);
            bay.setHorizontalRing(false);
            bay.setPlanDiagonalBracing(false);
        }
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:iron_block"));
        structure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        structure.setBracingAspectRatio(0.5);

        PowerLineGenerationResult result = generateStructure(structure);
        assertEquals(0, blocksWithMaterial(result, "minecraft:gold_block").size());
        int interior = 0;
        for (BlockRecord record : result.placementRecords.values()) {
            if (record.pos.getY() == 64 + 6 && "minecraft:iron_block".equals(record.baseBlockId())) {
                interior++;
            }
        }
        assertTrue(interior <= 4, "interior densified height should be four legs, not a ring; got " + interior);
    }

    @Test
    void tallBaySplitsXBracingIntoShortPanels() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 6, 4));
        structure.addStation(new TowerStation("s1", 12, 6, 4));
        for (TowerBay bay : structure.getBays()) {
            bay.setFrontBackBracing(BracingPattern.X);
            bay.setSideBracing(BracingPattern.NONE);
            bay.setHorizontalRing(false);
            bay.setPlanDiagonalBracing(false);
        }
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:iron_block"));
        structure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        structure.setBracingAspectRatio(0.5);

        PowerLineGenerationResult result = generateStructure(structure);
        boolean goldAtFrontCorners = false;
        for (BlockRecord record : result.placementRecords.values()) {
            if (!"minecraft:gold_block".equals(record.baseBlockId())) {
                continue;
            }
            if (Math.abs(record.pos.getY() - (64 + 6)) > 1) {
                continue;
            }
            if (record.pos.getX() <= -2 && Math.abs(record.pos.getZ()) >= 4) {
                goldAtFrontCorners = true;
                break;
            }
        }
        assertTrue(
            goldAtFrontCorners,
            "panel joint at mid-bay should land X braces on face corners, not a single long diagonal through the center");
    }

    @Test
    void taperedStationsProduceSlopedLegs() {
        TowerStructureDesign structure = taperedTower();
        PowerLineGenerationResult result = generateStructure(structure);
        Set<Integer> legYs = new HashSet<>();
        for (BlockRecord record : result.placementRecords.values()) {
            if ("minecraft:iron_bars".equals(record.baseBlockId())) {
                legYs.add(record.pos.getX());
            }
        }
        assertTrue(legYs.size() > 1);
    }

    @Test
    void xBracingProducesBothDiagonals() {
        TowerStructureDesign structure = twoStationTower();
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.X);
        PowerLineGenerationResult result = generateStructure(structure);
        assertTrue(result.structureBlockCount > 8);
    }

    @Test
    void horizontalRingConnectsStationCorners() {
        TowerStructureDesign structure = twoStationTower();
        TowerBay bay = structure.findOrCreateBay("s0", "s1");
        bay.setHorizontalRing(true);
        PowerLineGenerationResult result = generateStructure(structure);
        int y = 64 + 8;
        int ringBlocks = 0;
        for (BlockRecord record : result.placementRecords.values()) {
            if (record.pos.getY() == y) {
                ringBlocks++;
            }
        }
        assertTrue(ringBlocks >= 2);
    }

    @Test
    void allMembersAreVoxelContinuous() {
        TowerStructureDesign structure = taperedTower();
        PowerLineGenerationResult result = generateStructure(structure);
        for (BlockRecord record : result.placementRecords.values()) {
            if (!"minecraft:iron_bars".equals(record.baseBlockId())) {
                continue;
            }
            BlockPos pos = record.pos;
            boolean connected = hasNeighbor(result, pos.east())
                || hasNeighbor(result, pos.west())
                || hasNeighbor(result, pos.up())
                || hasNeighbor(result, pos.down())
                || hasNeighbor(result, pos.north())
                || hasNeighbor(result, pos.south());
            assertTrue(connected, "isolated block at " + pos);
        }
    }

    @Test
    void towerUsesConfiguredMaterials() {
        TowerStructureDesign structure = twoStationTower();
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:gold_block"));
        PowerLineGenerationResult result = generateStructure(structure);
        assertFalse(blocksWithMaterial(result, "minecraft:gold_block").isEmpty());
    }

    @Test
    void xAndKFaceBracingBothAddMembersBeyondLegsOnly() {
        TowerStructureDesign legsOnly = asymmetricTwoStationTower();
        legsOnly.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.NONE);
        legsOnly.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        legsOnly.findOrCreateBay("s0", "s1").setHorizontalRing(false);
        int legsCount = blocksWithMaterial(generateStructure(legsOnly), "minecraft:iron_bars").size();

        TowerStructureDesign xStructure = asymmetricTwoStationTower();
        xStructure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        xStructure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.X);
        xStructure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        xStructure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        TowerStructureDesign kStructure = asymmetricTwoStationTower();
        kStructure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        kStructure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.K);
        kStructure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        kStructure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        assertFalse(blocksWithMaterial(generateStructure(xStructure), "minecraft:gold_block").isEmpty());
        assertFalse(blocksWithMaterial(generateStructure(kStructure), "minecraft:gold_block").isEmpty());
        assertTrue(generateStructure(xStructure).structureBlockCount > legsCount);
        assertTrue(generateStructure(kStructure).structureBlockCount > legsCount);
    }

    @Test
    void kBracingAddsDiagonalMembersComparedToNone() {
        TowerStructureDesign noneStructure = asymmetricTwoStationTower();
        noneStructure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        noneStructure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.NONE);
        noneStructure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        noneStructure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        TowerStructureDesign kStructure = asymmetricTwoStationTower();
        kStructure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        kStructure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.K);
        kStructure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        kStructure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        int noneCount = blocksWithMaterial(generateStructure(noneStructure), "minecraft:gold_block").size();
        int kCount = blocksWithMaterial(generateStructure(kStructure), "minecraft:gold_block").size();
        assertTrue(kCount > noneCount);
    }

    @Test
    void thicknessTwoExpandsMemberFootprint() {
        TowerStructureDesign thin = twoStationTower();
        TowerStructureDesign thick = twoStationTower();
        thick.setLegProfile(new com.plot.plugin.powerline.design.structure.TowerMemberProfile(2));

        int thinCount = generateStructure(thin).structureBlockCount;
        int thickCount = generateStructure(thick).structureBlockCount;
        assertTrue(thickCount > thinCount);
    }

    @Test
    void towerInteriorRemainsOpenWithFaceBracing() {
        TowerStructureDesign structure = twoStationTower();
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(true);
        structure.findOrCreateBay("s0", "s1").setPlanDiagonalBracing(true);

        PowerLineGenerationResult result = generateStructure(structure);
        int groundY = 64;
        BlockPos center = new BlockPos(0, groundY + 4, 0);
        assertFalse(
            result.placementRecords.containsKey(center),
            "tower center should stay hollow even when plan diagonal is requested");
    }

    @Test
    void vFaceBracingIsSymmetricOnFace() {
        TowerStructureDesign structure = asymmetricTwoStationTower();
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.V);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(false);
        structure.findOrCreateBay("s0", "s1").setPlanDiagonalBracing(false);

        TowerStructureDesign none = asymmetricTwoStationTower();
        none.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.NONE);
        none.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);

        int vCount = blocksWithMaterial(generateStructure(structure), "minecraft:iron_bars").size();
        int legCount = blocksWithMaterial(generateStructure(none), "minecraft:iron_bars").size();
        assertTrue(vCount > legCount);
    }

    @Test
    void armHeightBetweenStationsGetsSupportRing() {
        TowerStructureDesign structure = TowerStructurePresets.smallLatticeTower();
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(false);
        structure.findOrCreateBay("s1", "s2").setHorizontalRing(false);
        structure.findOrCreateBay("s2", "s3").setHorizontalRing(false);

        int armHeight = 64 + 20;
        PowerLineGenerationResult result = generateStructure(structure);
        int ringBlocks = countBraceBlocksNearHeight(result, armHeight);
        assertTrue(ringBlocks >= 2, "expected support ring near arm height, got " + ringBlocks);
    }

    @Test
    void duplicateArmSupportRingsArePlacedOncePerHeight() {
        TowerStructureDesign singleArm = towerWithArmsAtHeight(6, 1);
        TowerStructureDesign duplicateArms = towerWithArmsAtHeight(6, 2);

        int singleCount = countBraceBlocksNearHeight(generateStructure(singleArm), 64 + 6);
        int duplicateCount = countBraceBlocksNearHeight(generateStructure(duplicateArms), 64 + 6);

        assertTrue(singleCount >= 4, "support ring should connect tower corners");
        assertEquals(singleCount, duplicateCount, "same-height arms should not duplicate support rings");
    }

    private static TowerStructureDesign towerWithArmsAtHeight(double armHeight, int armCount) {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 4, 3));
        structure.addStation(new TowerStation("s1", 12, 2, 1.5));
        structure.addBay(new TowerBay("s0", "s1"));
        structure.getBays().getFirst().setHorizontalRing(false);
        for (int i = 0; i < armCount; i++) {
            TowerArm arm = new TowerArm("arm_" + i, armHeight, 8 - i);
            arm.setSide(TowerArmSide.BOTH);
            arm.setShape(TowerArmShape.TRUSS);
            arm.setLongitudinalHalfWidth(1.0);
            structure.addArm(arm);
        }
        return structure;
    }

    @Test
    void diagonalBraceUsesPerVoxelIronBarStates() {
        TowerStructureDesign structure = asymmetricTwoStationTower();
        structure.setBraceMaterial(MaterialMix.single("minecraft:iron_bars"));
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        PowerLineGenerationResult result = generateStructure(structure);
        java.util.Set<String> barStates = new java.util.HashSet<>();
        for (BlockRecord record : result.placementRecords.values()) {
            if ("minecraft:iron_bars".equals(record.baseBlockId())) {
                barStates.add(record.newBlockId);
            }
        }
        assertTrue(barStates.size() > 1, "diagonal braces should vary iron_bars connections along voxel path");
    }

    @Test
    void frontBackBracingCoversBothFrontAndBackFaces() {
        TowerStructureDesign structure = twoStationTower();
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:iron_block"));
        structure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        structure.setBracingAspectRatio(0.5);
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        PowerLineGenerationResult result = generateStructure(structure);
        boolean front = false;
        boolean back = false;
        for (BlockRecord record : result.placementRecords.values()) {
            if (!"minecraft:gold_block".equals(record.baseBlockId())) {
                continue;
            }
            if (record.pos.getX() <= -1) {
                front = true;
            }
            if (record.pos.getX() >= 1) {
                back = true;
            }
        }
        assertTrue(front, "front face (negative forward) should have bracing");
        assertTrue(back, "back face (positive forward) should have bracing");
    }

    @Test
    void sideBracingCoversBothLeftAndRightFaces() {
        TowerStructureDesign structure = twoStationTower();
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:iron_block"));
        structure.setBraceMaterial(MaterialMix.single("minecraft:gold_block"));
        structure.setBracingAspectRatio(0.5);
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        PowerLineGenerationResult result = generateStructure(structure);
        boolean left = false;
        boolean right = false;
        for (BlockRecord record : result.placementRecords.values()) {
            if (!"minecraft:gold_block".equals(record.baseBlockId())) {
                continue;
            }
            if (record.pos.getZ() <= -1) {
                left = true;
            }
            if (record.pos.getZ() >= 1) {
                right = true;
            }
        }
        assertTrue(left, "left face (negative lateral) should have bracing");
        assertTrue(right, "right face (positive lateral) should have bracing");
    }

    @Test
    void taperedLegsAreMirrorImagesAcrossBothPlanes() {
        TowerStructureDesign structure = taperedTower();
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s1", "s2").setFrontBackBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s1", "s2").setSideBracing(BracingPattern.NONE);
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:iron_block"));

        PowerLineGenerationResult result = generateStructure(structure);
        Set<BlockPos> legs = blocksWithMaterial(result, "minecraft:iron_block");
        assertFalse(legs.isEmpty());
        for (BlockPos pos : legs) {
            assertTrue(legs.contains(new BlockPos(-pos.getX(), pos.getY(), pos.getZ())),
                "missing lateral mirror for " + pos);
            assertTrue(legs.contains(new BlockPos(pos.getX(), pos.getY(), -pos.getZ())),
                "missing longitudinal mirror for " + pos);
            assertTrue(legs.contains(new BlockPos(-pos.getX(), pos.getY(), -pos.getZ())),
                "missing diagonal mirror for " + pos);
        }
    }

    @Test
    void verticalLegsSnapToMirrorCellsAboutOrigin() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 7.3, 4.2));
        structure.addStation(new TowerStation("s1", 8, 7.3, 4.2));
        structure.addBay(new TowerBay("s0", "s1"));
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(false);
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:iron_block"));

        PowerLineGenerationResult result = generateStructure(structure);
        Set<Integer> xs = new HashSet<>();
        Set<Integer> zs = new HashSet<>();
        for (BlockRecord record : result.placementRecords.values()) {
            if (!"minecraft:iron_block".equals(record.baseBlockId())) {
                continue;
            }
            xs.add(record.pos.getX());
            zs.add(record.pos.getZ());
        }
        for (int x : xs) {
            assertTrue(xs.contains(-x), "missing mirrored leg X at " + (-x) + " from " + x);
        }
        for (int z : zs) {
            assertTrue(zs.contains(-z), "missing mirrored leg Z at " + (-z) + " from " + z);
        }
    }

    @Test
    void legsRemainContinuousWhenFaceIsXBraced() {
        TowerStructureDesign structure = twoStationTower();
        structure.setPrimaryMaterial(MaterialMix.single("minecraft:iron_block"));
        structure.setBraceMaterial(MaterialMix.single("minecraft:iron_bars"));
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setHorizontalRing(false);

        PowerLineGenerationResult result = generateStructure(structure);
        for (BlockPos leg : blocksWithMaterial(result, "minecraft:iron_block")) {
            assertEquals(
                PlacementCategory.LEG,
                result.placementCategories.get(leg),
                "main leg voxel should not be replaced by bracing at " + leg);
        }
        assertTrue(
            blocksWithMaterial(result, "minecraft:iron_block").size() >= 4,
            "each corner leg should remain a continuous iron_block column");
    }

    @Test
    void xBracingProducesDiagonalEndpoints() {
        TowerStructureDesign structure = twoStationTower();
        structure.findOrCreateBay("s0", "s1").setFrontBackBracing(BracingPattern.X);
        structure.findOrCreateBay("s0", "s1").setSideBracing(BracingPattern.NONE);
        PowerLineGenerationResult result = generateStructure(structure);
        boolean hasMidHeightBrace = false;
        for (BlockRecord record : result.placementRecords.values()) {
            int y = record.pos.getY();
            if (y > 64 && y < 64 + 8 && "minecraft:iron_bars".equals(record.baseBlockId())) {
                hasMidHeightBrace = true;
                break;
            }
        }
        assertTrue(hasMidHeightBrace);
    }

    private static boolean hasNeighbor(PowerLineGenerationResult result, BlockPos neighbor) {
        BlockRecord record = result.placementRecords.get(neighbor);
        return record != null && "minecraft:iron_bars".equals(record.baseBlockId())
            || record != null && "minecraft:gold_block".equals(record.baseBlockId());
    }

    private static int countBraceBlocksNearHeight(PowerLineGenerationResult result, int worldY) {
        return countBlocksNearHeight(result, worldY, "minecraft:iron_bars");
    }

    private static int countBlocksNearHeight(PowerLineGenerationResult result, int worldY, String material) {
        int count = 0;
        for (BlockRecord record : result.placementRecords.values()) {
            if (Math.abs(record.pos.getY() - worldY) <= 1 && material.equals(record.baseBlockId())) {
                count++;
            }
        }
        return count;
    }

    private static Set<BlockPos> blocksWithMaterial(PowerLineGenerationResult result, String material) {
        Set<BlockPos> blocks = new HashSet<>();
        for (BlockRecord record : result.placementRecords.values()) {
            if (material.equals(record.baseBlockId())) {
                blocks.add(record.pos);
            }
        }
        return blocks;
    }

    private static TowerStructureDesign asymmetricTwoStationTower() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 4, 2));
        structure.addStation(new TowerStation("s1", 8, 3, 1));
        structure.addBay(new TowerBay("s0", "s1"));
        return structure;
    }

    private static TowerStructureDesign twoStationTower() {
        TowerStructureDesign structure = new TowerStructureDesign();
        TowerStation s0 = new TowerStation("s0", 0, 3, 3);
        TowerStation s1 = new TowerStation("s1", 8, 2, 2);
        structure.addStation(s0);
        structure.addStation(s1);
        structure.addBay(new TowerBay("s0", "s1"));
        return structure;
    }

    private static TowerStructureDesign taperedTower() {
        TowerStructureDesign structure = new TowerStructureDesign();
        structure.addStation(new TowerStation("s0", 0, 5, 5));
        structure.addStation(new TowerStation("s1", 8, 4, 4));
        structure.addStation(new TowerStation("s2", 16, 2, 2));
        structure.addBay(new TowerBay("s0", "s1"));
        structure.addBay(new TowerBay("s1", "s2"));
        return structure;
    }

    private static PowerLineGenerationResult generateStructure(TowerStructureDesign structure) {
        PowerLineFootprint footprint = new PowerLineFootprint(List.of(new Vec2d(0, 0), new Vec2d(10, 0)));
        PowerLineGenerationResult result = new PowerLineGenerationResult(footprint);
        PoleFrame frame = PoleFrame.fromPole(new Vec2d(0, 0), new Vec2d(1, 0), 64);
        TowerStructureGenerator.generate(
            structure,
            frame,
            footprint,
            result,
            identityCoordinates(),
            projection(),
            flatTerrain(64));
        return result;
    }

    private static ICoordinateService identityCoordinates() {
        return com.plot.test.world.IdentityCoordinateService.INSTANCE;
    }

    private static IBlockProjectionService projection() {
        return new IBlockProjectionService() {
            @Override
            public String getBlockIdAt(BlockPos pos) {
                return "minecraft:air";
            }

            @Override
            public boolean setBlockAt(BlockPos pos, String blockId) {
                return true;
            }

            @Override
            public PlacementReadiness checkWorldModificationReadiness() {
                return PlacementReadiness.ok();
            }
        };
    }

    private static TerrainSampler flatTerrain(int y) {
        return new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d planPoint) {
                return y;
            }

            @Override
            public boolean isSolidBlock(int worldX, int y, int worldZ) {
                return false;
            }
        };
    }
}
