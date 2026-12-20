package com.plot.plugin.road.ui.editor;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadMarkingPasses;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.VariableCrossSectionPersistence;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.CrossSectionDraft;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrossSectionAuditRegressionTest {

    @Test
    void resolveWithReportDoesNotMutateInputRoadCrossSection() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadCrossSection section = new RoadCrossSection();
        assertNull(section.getCarriageway().getLaneCount());
        assertNull(section.getCarriageway().getDefaultLaneWidth());
        assertNull(section.getCarriageway().getWidth());

        ResolvedCrossSection.resolveWithReport(section, config);

        assertNull(section.getCarriageway().getLaneCount(), "只读解析不得篡改输入车道数");
        assertNull(section.getCarriageway().getDefaultLaneWidth(), "只读解析不得篡改输入默认车道宽");
        assertNull(section.getCarriageway().getWidth(), "只读解析不得篡改输入总宽");
    }

    @Test
    void resolvedCrossSectionFallsBackToConfigForNullableInheritedFields() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        config.setLaneCount(2);
        config.setIncludeBikeLane(true);
        config.setBikeLaneWidth(2);
        config.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        config.setIncludeMedian(true);
        config.setMedianHeight(2);
        config.setMarkingMaterial("minecraft:yellow_concrete");
        config.setStreetlightSpacing(24);

        RoadCrossSection inheriting = new RoadCrossSection();
        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(inheriting, config);

        assertTrue(resolved.includeBikeLane);
        assertEquals(2, resolved.bikeLaneWidth);
        assertEquals(CenterLineStyle.DOUBLE_SOLID, resolved.centerLineStyle);
        assertTrue(resolved.includeMedian);
        assertEquals(2, resolved.medianHeight);
        assertEquals("minecraft:yellow_concrete", resolved.markingMaterial);
        assertEquals(24, resolved.streetlightSpacing);
    }

    @Test
    void valueEqualityWorksOnMaterialMixAndStationCrossSection() {
        MaterialMix a = new MaterialMix("minecraft:stone", "minecraft:cobblestone", 0.25f);
        MaterialMix b = a.copy();
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());

        RoadVariableCrossSections vcs = new RoadVariableCrossSections();
        vcs.addStation(StationCrossSection.at(10.0, new RoadCrossSection()));
        assertEquals(vcs, vcs.copy());
    }

    @Test
    void switchingToUniformLaneWidthClearsStaleExplicitLaneWidths() {
        RoadCrossSection section = new RoadCrossSection();
        section.getCarriageway().setLaneCount(2);
        section.getCarriageway().setLaneWidthAt(0, 4);
        section.getCarriageway().setLaneWidthAt(1, 2);

        RoadSystemConfig config = new RoadSystemConfig("road_system");
        CrossSectionDraft baseline = CrossSectionDraft.fromCrossSection(section, config);
        CrossSectionDraft edited = CrossSectionDraft.fromCrossSection(section, config);
        edited.setDefaultLaneWidth(3); // 清空分车道宽回到均宽 3

        edited.applyChangedFieldsOnto(section, baseline);
        assertEquals(List.of(3, 3), section.getCarriageway().resolveLaneWidths());
    }

    @Test
    void singleLaneRailMarkingsAndBridgeGuardrailPreviewWork() {
        RoadSystemConfig config = new RoadSystemConfig("road_system");
        RoadCrossSection railSection = new RoadCrossSection();
        railSection.getCarriageway().setLaneCount(1);
        railSection.getMarkings().setCenterLineStyle(CenterLineStyle.RAIL);
        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(railSection, config);

        assertTrue(RoadMarkingPasses.hasAnyMarkings(resolved), "单车道铁路应保留中心轨标线");
        assertFalse(RoadMarkingPasses.fromCrossSection(resolved).isEmpty());

        Road road = new Road("bridge_test");
        road.setIncludeBridgeGuardrail(true);
        road.setBridgeGuardrailHeightBlocks(2);
        road.setBridgeGuardrailMaterial("minecraft:iron_bars");
        ResolvedCrossSection roadResolved = road.getCrossSection().resolve(config);
        ResolvedBridgeStructure bridge = ResolvedBridgeStructure.resolve(road, config)
            .withCarriagewayWidth(roadResolved.carriagewayWidth);
        var voxels = CrossSectionSegmentPreview.buildSurfaceSegment(roadResolved, bridge, 12);
        boolean hasGuardrail = voxels.stream().anyMatch(v ->
            v.position().getY() == 1 && "minecraft:iron_bars".equals(v.block()));
        assertTrue(hasGuardrail, "3D 路段预览应包含桥梁护栏体素");
    }

    @Test
    void variableCrossSectionPersistenceSkipsCorruptStations() {
        RoadVariableCrossSections valid = new RoadVariableCrossSections();
        valid.addStation(StationCrossSection.at(5.0, new RoadCrossSection()));
        valid.addStation(StationCrossSection.at(12.0, new RoadCrossSection()));
        var data = VariableCrossSectionPersistence.toData(valid);
        assertNotNull(data);
        // 模拟损坏的负桩号条目
        data.stations.getFirst().station = -5.0;

        RoadVariableCrossSections loaded = VariableCrossSectionPersistence.fromData(data);
        assertNotNull(loaded);
        assertEquals(1, loaded.getStations().size());
        assertEquals(12.0, loaded.getStations().getFirst().getStation(), 1e-6);
    }
}
