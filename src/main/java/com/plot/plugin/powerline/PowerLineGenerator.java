package com.plot.plugin.powerline;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.PluginProjectionContext;
import com.plot.api.world.WorldProjectionUnavailableException;
import com.plot.core.material.MaterialMix;
import com.plot.core.material.MaterialMixResolver;
import com.plot.plugin.powerline.design.PoleDesign;
import com.plot.plugin.powerline.design.PoleDesignResolver;
import com.plot.plugin.powerline.design.family.PoleDesignAssignmentResolver;
import com.plot.plugin.powerline.design.family.TowerFamilyResolver;
import com.plot.plugin.powerline.placement.GenerationVoxelSink;
import com.plot.plugin.powerline.placement.PoleLayerVoxelPlacer;
import com.plot.plugin.powerline.placement.PolePlacementBase;
import com.plot.plugin.powerline.placement.PlacementCategory;
import com.plot.plugin.powerline.placement.PlacementWriter;
import com.plot.plugin.powerline.placement.PoleSiteDecorationClearance;
import com.plot.plugin.powerline.placement.StructureAwareDecorationClearance;
import com.plot.plugin.powerline.placement.StructureFoundationGenerator;
import com.plot.plugin.powerline.placement.TowerFoundationPlan;
import com.plot.plugin.powerline.placement.TowerFoundationResolver;
import com.plot.plugin.powerline.design.structure.TowerStation;
import com.plot.plugin.powerline.design.ConductorAttachmentPresets;
import com.plot.plugin.powerline.design.family.VisualTowerResolver;
import com.plot.plugin.powerline.design.parametric.TowerBuildEnvelope;
import com.plot.plugin.powerline.design.parametric.TowerBuildEnvelopeResolver;
import com.plot.plugin.powerline.design.parametric.TowerLineBuildEnvelope;
import com.plot.plugin.powerline.design.parametric.TowerParametricEditor;
import com.plot.plugin.powerline.design.parametric.TowerParametricLinePlacement;
import com.plot.plugin.powerline.style.EffectivePoleDesignResolver;
import com.plot.plugin.powerline.style.ParametricStyleTowerApplicator;
import com.plot.plugin.powerline.design.structure.TowerStructureValidator;
import com.plot.plugin.powerline.design.structure.TowerValidationIssue;
import com.plot.plugin.powerline.design.structure.TowerValidationSeverity;
import com.plot.plugin.powerline.equipment.JumperWireGenerator;
import com.plot.plugin.powerline.equipment.LineEquipmentGenerator;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.model.PowerPoleSite;
import com.plot.plugin.powerline.model.TowerRole;
import com.plot.core.geometry.WorldCoordinateUtils;
import com.plot.core.terrain.TerrainSampler;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;

/**
 * 电力线路生成器：立杆 + 多挂点导线。
 */
public class PowerLineGenerator {
    private final ICoordinateService coordinateTransformer;
    private final IBlockProjectionService projectionHandler;
    private final PowerLineAttachmentResolver attachmentResolver;

    public PowerLineGenerator(
            ICoordinateService coordinateTransformer,
            IBlockProjectionService projectionHandler) {
        this.coordinateTransformer = java.util.Objects.requireNonNull(
            coordinateTransformer, "coordinateTransformer");
        this.projectionHandler = java.util.Objects.requireNonNull(
            projectionHandler, "projectionHandler");
        this.attachmentResolver = new PowerLineAttachmentResolver(coordinateTransformer);
    }

    public PowerLineGenerationResult generate(
            PowerLineFootprint footprint,
            TerrainSampler terrain,
            PoleDesignResolver designResolver) {
        PowerLineGenerationResult result = new PowerLineGenerationResult(footprint);
        if (footprint == null || terrain == null) {
            return result;
        }

        PluginProjectionContext projection;
        try {
            projection = PluginProjectionContext.capture(coordinateTransformer);
        } catch (WorldProjectionUnavailableException e) {
            return result;
        }

        List<PowerPoleSite> sites = PowerPoleLayoutUtils.computePoleSites(
            footprint, projection.coordinates());
        result.poleCount = sites.size();
        result.poleSites.addAll(sites.stream().map(PowerPoleSite::copy).toList());
        if (sites.isEmpty()) {
            return result;
        }

        PoleDesignAssignmentResolver assignmentResolver = new PoleDesignAssignmentResolver(
            designResolver,
            new TowerFamilyResolver());

        TowerLineBuildEnvelope lineEnvelope = TowerBuildEnvelopeResolver.fromPoleSites(sites, terrain);

        Set<String> emittedParametricLineWarnings = new LinkedHashSet<>();
        List<PolePlacement> placements = new ArrayList<>(sites.size());
        for (int i = 0; i < sites.size(); i++) {
            placements.add(buildPolePlacement(
                sites.get(i),
                sites,
                i,
                footprint,
                assignmentResolver,
                designResolver,
                terrain,
                lineEnvelope,
                emittedParametricLineWarnings,
                projection.coordinates(),
                result));
        }
        result.polePlacements.addAll(placements);

        boolean closedLoop = footprint.isClosedLoop();
        int siteCount = placements.size();
        for (int i = 0; i < siteCount; i++) {
            if (!placements.get(i).isValid()) {
                continue;
            }
            TowerRole role = placements.get(i).role();
            if ((role == TowerRole.ANGLE || role == TowerRole.TERMINAL || role == TowerRole.DEAD_END)
                    && (closedLoop || (i > 0 && i < siteCount - 1))) {
                int previousIndex = closedLoop ? (i - 1 + siteCount) % siteCount : i - 1;
                int nextIndex = closedLoop ? (i + 1) % siteCount : i + 1;
                Vec2d incoming = sites.get(i).getPlanPosition()
                    .subtract(sites.get(previousIndex).getPlanPosition());
                Vec2d outgoing = sites.get(nextIndex).getPlanPosition()
                    .subtract(sites.get(i).getPlanPosition());
                JumperWireGenerator.generateForAngleTower(
                    placements.get(i),
                    incoming,
                    outgoing,
                    footprint,
                    result,
                    projection.coordinates(),
                    projectionHandler);
            }
        }

        int spanCount = closedLoop ? siteCount : siteCount - 1;
        for (int span = 0; span < spanCount; span++) {
            int nextIndex = closedLoop ? (span + 1) % siteCount : span + 1;
            if (!isSpanGenerable(placements, span, nextIndex)) {
                continue;
            }
            ConductorSpanGenerator.generateBetween(
                placements.get(span),
                placements.get(nextIndex),
                span,
                nextIndex,
                sites.get(span).getId(),
                sites.get(nextIndex).getId(),
                footprint,
                terrain,
                result,
                projection.coordinates(),
                projectionHandler);
        }
        return result;
    }

    private PolePlacement buildPolePlacement(
            PowerPoleSite site,
            List<PowerPoleSite> sites,
            int index,
            PowerLineFootprint footprint,
            PoleDesignAssignmentResolver assignmentResolver,
            PoleDesignResolver designResolver,
            TerrainSampler terrain,
            TowerLineBuildEnvelope lineEnvelope,
            Set<String> emittedParametricLineWarnings,
            ICoordinateService frozenCoordinates,
            PowerLineGenerationResult result) {
        Vec2d planPoint = site.getPlanPosition();
        PolePlacementBase placementBase = PolePlacementBase.resolve(planPoint, terrain);
        int buildBaseY = placementBase.buildBaseY();
        Vec2d tangent = computePoleTangentFromSites(sites, index, footprint.isClosedLoop());
        PoleFrame frame = PoleFrame.fromPole(planPoint, tangent, buildBaseY);

        double pathPerimeterBlocks = footprint.isClosedLoop()
            ? footprint.resolveSourcePath().worldLength(frozenCoordinates)
            : 0.0;
        double maxAdjacentSpan = VisualTowerResolver.maxAdjacentSpanBlocks(
            sites,
            index,
            footprint.isClosedLoop(),
            pathPerimeterBlocks);
        PoleDesignAssignmentResolver.AssignmentResult assignment =
            assignmentResolver.resolve(site, footprint, maxAdjacentSpan);
        result.warnings.addAll(assignment.warnings());
        PoleDesign design = assignment.design();
        TowerBuildEnvelope parametricEnvelope = lineEnvelope.constraintEnvelope();
        if (design != null && footprint.hasParametricTowerConfig()) {
            design = ParametricStyleTowerApplicator.apply(
                design,
                footprint.getParametricTowerConfig(),
                parametricEnvelope,
                footprint);
        }
        if (design != null) {
            TowerParametricLinePlacement.PreparationResult prepared =
                TowerParametricLinePlacement.prepare(design, lineEnvelope);
            design = prepared.design();
            emitParametricLineWarnings(prepared.warnings(), lineEnvelope, result, emittedParametricLineWarnings);
        }
        if (design != null && !design.hasEnabledAttachments()) {
            design = design.copy();
            design.ensureDefaultConductorAttachments();
        }
        if (isParametricBlocked(design, parametricEnvelope)) {
            result.warnings.add("parametric.constraint_error");
            result.recordRole(site.getRole());
            return invalidPolePlacement(
                planPoint,
                frame,
                design,
                buildBaseY,
                site,
                assignment.resolvedDesignId());
        }
        if (design != null) {
            design = EffectivePoleDesignResolver.applyLineOverrides(design, footprint);
        }
        if (hasBlockingStructureErrors(design, result)) {
            result.recordRole(site.getRole());
            return invalidPolePlacement(
                planPoint,
                frame,
                design,
                buildBaseY,
                site,
                assignment.resolvedDesignId());
        }

        boolean hasTowerStructure = design != null && design.hasTowerStructure();
        TowerFoundationPlan foundationPlan;
        if (hasTowerStructure) {
            TowerStation baseStation = resolveBaseStation(design);
            foundationPlan = TowerFoundationResolver.resolve(baseStation, frame, terrain);
            if (TowerFoundationResolver.exceedsUnevenWarningThreshold(foundationPlan)) {
                result.warnings.add(PowerLineGenerationI18n.towerBaseUneven(foundationPlan.unevenDeltaBlocks()));
            }
            buildBaseY = foundationPlan.referenceBuildBaseY();
            frame = PoleFrame.fromPole(planPoint, tangent, buildBaseY);
            StructureFoundationGenerator.fillTowerLegFoundations(
                foundationPlan,
                baseStation,
                frame,
                design.getTowerStructure().getPrimaryMaterial(),
                footprint.getId(),
                result,
                projectionHandler,
                frozenCoordinates);
        } else {
            PoleSiteDecorationClearance.clearAroundPole(
                planPoint,
                placementBase,
                design,
                footprint.effectivePoleHeight(),
                tangent,
                terrain,
                result,
                projectionHandler,
                frozenCoordinates);
            StructureFoundationGenerator.fillCenterColumn(
                planPoint,
                placementBase,
                footprint.getPoleMaterial(),
                footprint.getId(),
                result,
                projectionHandler,
                frozenCoordinates);
        }

        int legacyWireHangY;
        List<ResolvedAttachment> attachments;
        boolean usesAttachmentConductors;
        Set<BlockPos> structureBlocks = hasTowerStructure ? new LinkedHashSet<>() : null;
        PowerLineAttachmentResolver frozenAttachmentResolver = new PowerLineAttachmentResolver(frozenCoordinates);

        if (design != null) {
            if (hasTowerStructure) {
                legacyWireHangY = TowerStructureGenerator.generate(
                    design.getTowerStructure(),
                    frame,
                    footprint,
                    result,
                    frozenCoordinates,
                    projectionHandler,
                    terrain,
                    structureBlocks);
                StructureAwareDecorationClearance.clearNearStructureBlocks(
                    structureBlocks,
                    terrain,
                    result,
                    projectionHandler);
            } else {
                legacyWireHangY = applyPoleDesign(
                    design, planPoint, placementBase, tangent, footprint, result, frozenCoordinates);
            }
            attachments = frozenAttachmentResolver.resolve(design, frame);
            usesAttachmentConductors = design.hasEnabledAttachments();
            for (ResolvedAttachment attachment : attachments) {
                LineEquipmentGenerator.place(attachment, frame, footprint, result, projectionHandler);
            }
        } else {
            legacyWireHangY = buildBaseY + (int) Math.round(footprint.effectivePoleHeight());
            generateDefaultPole(planPoint, placementBase, legacyWireHangY, footprint, result, frozenCoordinates);
            PoleDesign synthetic = new PoleDesign("_default_pole", "Default");
            synthetic.setAttachments(ConductorAttachmentPresets.singleConductor(footprint.effectivePoleHeight()));
            attachments = frozenAttachmentResolver.resolve(synthetic, frame);
            usesAttachmentConductors = !attachments.isEmpty();
        }

        result.recordRole(site.getRole());

        return new PolePlacement(
            planPoint,
            frame,
            design,
            attachments,
            legacyWireHangY,
            usesAttachmentConductors,
            site.getRole(),
            assignment.resolvedDesignId(),
            site.getStationing(),
            true);
    }

    static boolean isParametricBlocked(PoleDesign design, TowerBuildEnvelope envelope) {
        return design != null
            && design.isParametricMode()
            && TowerParametricEditor.hasBlockingErrors(design, envelope);
    }

    static boolean hasBlockingStructureErrors(PoleDesign design, PowerLineGenerationResult result) {
        if (design == null || !design.hasTowerStructure()) {
            return false;
        }
        boolean blocked = false;
        for (TowerValidationIssue issue : TowerStructureValidator.validate(design)) {
            if (issue.severity() == TowerValidationSeverity.ERROR) {
                blocked = true;
            }
            if (issue.severity() != TowerValidationSeverity.INFO) {
                result.warnings.add(issue.localizedMessage());
            }
        }
        return blocked;
    }

    static boolean isSpanGenerable(List<PolePlacement> placements, int fromIndex, int toIndex) {
        return placements.get(fromIndex).isValid()
            && placements.get(toIndex).isValid();
    }

    static PolePlacement invalidPolePlacement(
            Vec2d planPoint,
            PoleFrame frame,
            PoleDesign design,
            int buildBaseY,
            PowerPoleSite site,
            String resolvedDesignId) {
        return new PolePlacement(
            planPoint,
            frame,
            design,
            List.of(),
            buildBaseY,
            false,
            site.getRole(),
            resolvedDesignId,
            site.getStationing(),
            false);
    }

    private static TowerStation resolveBaseStation(PoleDesign design) {
        if (design == null || !design.hasTowerStructure()) {
            return null;
        }
        var stations = design.getTowerStructure().sortedStations();
        return stations.isEmpty() ? null : stations.getFirst();
    }

    private void generateDefaultPole(
            Vec2d planPoint,
            PolePlacementBase placementBase,
            int poleTopY,
            PowerLineFootprint footprint,
            PowerLineGenerationResult result,
            ICoordinateService coords) {
        BlockPos column = WorldCoordinateUtils.canvasToBlockXZ(planPoint, coords);
        MaterialMix poleMaterial = footprint.getPoleMaterial();
        for (int y = placementBase.poleLayerStartY(); y <= poleTopY; y++) {
            BlockPos pos = new BlockPos(column.getX(), y, column.getZ());
            String blockId = MaterialMixResolver.resolve(poleMaterial, pos, footprint.getId());
            PlacementWriter.put(result, projectionHandler, pos, blockId, PlacementCategory.STRUCTURE);
        }
    }

    int applyPoleDesign(
            PoleDesign design,
            Vec2d planPoint,
            PolePlacementBase placementBase,
            Vec2d tangent,
            PowerLineFootprint footprint,
            PowerLineGenerationResult result) {
        return applyPoleDesign(design, planPoint, placementBase, tangent, footprint, result, coordinateTransformer);
    }

    int applyPoleDesign(
            PoleDesign design,
            Vec2d planPoint,
            PolePlacementBase placementBase,
            Vec2d tangent,
            PowerLineFootprint footprint,
            PowerLineGenerationResult result,
            ICoordinateService coords) {
        int buildBaseY = placementBase.buildBaseY();
        int wireHangY = design.wireHangHeightFromGround(buildBaseY);
        Vec2d direction = tangent.lengthSquared() > 1e-12 ? tangent.normalize() : new Vec2d(1, 0);
        Vec2d normal = WorldCoordinateUtils.leftNormal(direction);
        PoleLayerVoxelPlacer.placeDesign(
            design,
            planPoint,
            placementBase.poleLayerStartY(),
            normal,
            new GenerationVoxelSink(result, projectionHandler),
            footprint.getId(),
            PoleLayerVoxelPlacer.worldMapper(coords),
            PoleLayerVoxelPlacer.worldWorldMapper(coords));
        return wireHangY;
    }

    static int computeWireHangHeight(int groundY, PoleDesign design) {
        return design.wireHangHeightFromGround(groundY);
    }

    static Vec2d computePoleTangent(List<Vec2d> poles, int index, boolean closedLoop) {
        if (poles == null || poles.size() < 2) {
            return new Vec2d(1, 0);
        }
        int size = poles.size();
        if (!closedLoop) {
            if (index <= 0) {
                return poles.get(1).subtract(poles.get(0));
            }
            if (index >= size - 1) {
                return poles.get(index).subtract(poles.get(index - 1));
            }
        }
        int previousIndex = closedLoop ? (index - 1 + size) % size : index - 1;
        int nextIndex = closedLoop ? (index + 1) % size : index + 1;
        Vec2d incoming = poles.get(index).subtract(poles.get(previousIndex));
        Vec2d outgoing = poles.get(nextIndex).subtract(poles.get(index));
        Vec2d inNorm = incoming.lengthSquared() > 1e-12 ? incoming.normalize() : incoming;
        Vec2d outNorm = outgoing.lengthSquared() > 1e-12 ? outgoing.normalize() : outgoing;
        Vec2d bisector = inNorm.add(outNorm);
        if (bisector.lengthSquared() < 1e-12) {
            return inNorm.lengthSquared() > 1e-12 ? inNorm : outNorm;
        }
        return bisector;
    }

    static Vec2d computePoleTangentFromSites(List<PowerPoleSite> sites, int index, boolean closedLoop) {
        if (sites == null || sites.size() < 2) {
            return new Vec2d(1, 0);
        }
        List<Vec2d> positions = new ArrayList<>(sites.size());
        for (PowerPoleSite site : sites) {
            positions.add(site.getPlanPosition());
        }
        return computePoleTangent(positions, index, closedLoop);
    }

    private static void emitParametricLineWarnings(
            List<String> warnings,
            TowerLineBuildEnvelope lineEnvelope,
            PowerLineGenerationResult result,
            Set<String> emittedParametricLineWarnings) {
        for (String warning : warnings) {
            if (!emittedParametricLineWarnings.add(warning)) {
                continue;
            }
            if (warning.startsWith("parametric.height_clamped_for_line:")) {
                int maxHeight = Integer.parseInt(warning.substring(warning.indexOf(':') + 1));
                result.warnings.add(PowerLineGenerationI18n.parametricHeightClampedForLine(
                    maxHeight,
                    lineEnvelope.limitingSiteIndex() + 1));
            } else if ("parametric.world_height_exceeded_on_line".equals(warning)) {
                result.warnings.add(PowerLineGenerationI18n.parametricWorldHeightExceededOnLine());
            }
        }
    }

}
