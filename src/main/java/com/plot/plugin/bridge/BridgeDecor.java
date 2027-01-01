package com.plot.plugin.bridge;

import com.plot.core.block.BlockSpec;
import com.plot.plugin.bridge.BridgePlacementPlan.Write;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeProject.Role;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Land;
import java.util.*;

/**
 * Optional architectural finishing touches:
 * 1) smoothGrade: places matching bottom slabs at 1-block profile grade transitions;
 * 2) pierFooting: widens pier bases by 1 block at the ground/riverbed contact layer;
 * 3) portalLights: adds bridgehead lamp posts and tower/arch crown accent lighting.
 */
public record BridgeDecor(boolean smoothGrade, boolean pierFooting, boolean portalLights, String lightMaterial) {
    public static final String DEFAULT_LIGHT = "minecraft:lantern";

    public BridgeDecor(boolean smoothGrade, boolean pierFooting, boolean portalLights) {
        this(smoothGrade, pierFooting, portalLights, null);
    }

    public BridgeDecor {
        lightMaterial = lightMaterial == null || lightMaterial.isBlank()
            ? null : BridgeProject.canonicalState(lightMaterial);
    }

    public boolean isEmpty() {
        return !smoothGrade && !pierFooting && !portalLights;
    }

    public String resolvedLightMaterial() {
        return lightMaterial == null ? DEFAULT_LIGHT : lightMaterial;
    }

    private static final Map<String, String> SLAB_MAP = Map.ofEntries(
        Map.entry("minecraft:stone", "minecraft:stone_slab[type=bottom]"),
        Map.entry("minecraft:smooth_stone", "minecraft:smooth_stone_slab[type=bottom]"),
        Map.entry("minecraft:stone_bricks", "minecraft:stone_brick_slab[type=bottom]"),
        Map.entry("minecraft:mossy_stone_bricks", "minecraft:mossy_stone_brick_slab[type=bottom]"),
        Map.entry("minecraft:cobblestone", "minecraft:cobblestone_slab[type=bottom]"),
        Map.entry("minecraft:mossy_cobblestone", "minecraft:mossy_cobblestone_slab[type=bottom]"),
        Map.entry("minecraft:andesite", "minecraft:andesite_slab[type=bottom]"),
        Map.entry("minecraft:polished_andesite", "minecraft:polished_andesite_slab[type=bottom]"),
        Map.entry("minecraft:diorite", "minecraft:diorite_slab[type=bottom]"),
        Map.entry("minecraft:polished_diorite", "minecraft:polished_diorite_slab[type=bottom]"),
        Map.entry("minecraft:granite", "minecraft:granite_slab[type=bottom]"),
        Map.entry("minecraft:polished_granite", "minecraft:polished_granite_slab[type=bottom]"),
        Map.entry("minecraft:deepslate_bricks", "minecraft:deepslate_brick_slab[type=bottom]"),
        Map.entry("minecraft:deepslate_tiles", "minecraft:deepslate_tile_slab[type=bottom]"),
        Map.entry("minecraft:polished_deepslate", "minecraft:polished_deepslate_slab[type=bottom]"),
        Map.entry("minecraft:cobbled_deepslate", "minecraft:cobbled_deepslate_slab[type=bottom]"),
        Map.entry("minecraft:blackstone", "minecraft:blackstone_slab[type=bottom]"),
        Map.entry("minecraft:polished_blackstone", "minecraft:polished_blackstone_slab[type=bottom]"),
        Map.entry("minecraft:polished_blackstone_bricks", "minecraft:polished_blackstone_brick_slab[type=bottom]"),
        Map.entry("minecraft:bricks", "minecraft:brick_slab[type=bottom]"),
        Map.entry("minecraft:mud_bricks", "minecraft:mud_brick_slab[type=bottom]"),
        Map.entry("minecraft:sandstone", "minecraft:sandstone_slab[type=bottom]"),
        Map.entry("minecraft:smooth_sandstone", "minecraft:smooth_sandstone_slab[type=bottom]"),
        Map.entry("minecraft:red_sandstone", "minecraft:red_sandstone_slab[type=bottom]"),
        Map.entry("minecraft:quartz_block", "minecraft:quartz_slab[type=bottom]"),
        Map.entry("minecraft:smooth_quartz", "minecraft:smooth_quartz_slab[type=bottom]"),
        Map.entry("minecraft:oak_planks", "minecraft:oak_slab[type=bottom]"),
        Map.entry("minecraft:spruce_planks", "minecraft:spruce_slab[type=bottom]"),
        Map.entry("minecraft:birch_planks", "minecraft:birch_slab[type=bottom]"),
        Map.entry("minecraft:jungle_planks", "minecraft:jungle_slab[type=bottom]"),
        Map.entry("minecraft:acacia_planks", "minecraft:acacia_slab[type=bottom]"),
        Map.entry("minecraft:dark_oak_planks", "minecraft:dark_oak_slab[type=bottom]"),
        Map.entry("minecraft:mangrove_planks", "minecraft:mangrove_slab[type=bottom]"),
        Map.entry("minecraft:cherry_planks", "minecraft:cherry_slab[type=bottom]"),
        Map.entry("minecraft:bamboo_planks", "minecraft:bamboo_slab[type=bottom]"),
        Map.entry("minecraft:crimson_planks", "minecraft:crimson_slab[type=bottom]"),
        Map.entry("minecraft:warped_planks", "minecraft:warped_slab[type=bottom]"),
        Map.entry("minecraft:prismarine", "minecraft:prismarine_slab[type=bottom]"),
        Map.entry("minecraft:prismarine_bricks", "minecraft:prismarine_brick_slab[type=bottom]"),
        Map.entry("minecraft:dark_prismarine", "minecraft:dark_prismarine_slab[type=bottom]"),
        Map.entry("minecraft:purpur_block", "minecraft:purpur_slab[type=bottom]"),
        Map.entry("minecraft:gray_concrete", "minecraft:polished_deepslate_slab[type=bottom]"),
        Map.entry("minecraft:light_gray_concrete", "minecraft:smooth_stone_slab[type=bottom]"),
        Map.entry("minecraft:black_concrete", "minecraft:polished_blackstone_slab[type=bottom]"),
        Map.entry("minecraft:white_concrete", "minecraft:smooth_quartz_slab[type=bottom]"),
        Map.entry("minecraft:deepslate", "minecraft:cobbled_deepslate_slab[type=bottom]"),
        Map.entry("minecraft:basalt", "minecraft:polished_blackstone_slab[type=bottom]"),
        Map.entry("minecraft:polished_basalt", "minecraft:polished_blackstone_slab[type=bottom]")
    );

    static String slabFor(String blockState) {
        if (blockState == null || blockState.isBlank()) return null;
        String id = BlockSpec.parse(blockState).blockId();
        return SLAB_MAP.get(id);
    }

    private record Pos(int x, int y, int z) {}

    static void append(Design design, SlabPlanner.Site site, Map<Role, String> palette,
                       List<Write> writes, Map<Write, Role> roles, ProbeBudget budget) {
        BridgeDecor decor = design.section().decor();
        if (decor == null || decor.isEmpty()) return;

        Set<Pos> occupied = new HashSet<>(writes.size() * 2);
        for (Write w : writes) occupied.add(new Pos(w.x(), w.y(), w.z()));

        if (decor.smoothGrade() && design.profile() != null) {
            appendSmoothGradeSlabs(site, writes, roles, occupied);
        }
        if (decor.pierFooting() && design.section().support() != null) {
            appendPierFootings(site, palette, writes, roles, occupied, budget);
        }
        if (decor.portalLights()) {
            appendPortalAndCrownLights(design, decor, site, palette, writes, roles, occupied, budget);
        }
    }

    private static void appendSmoothGradeSlabs(SlabPlanner.Site site, List<Write> writes,
                                               Map<Write, Role> roles, Set<Pos> occupied) {
        Map<Cell, Write> deckTop = new LinkedHashMap<>();
        for (Write w : writes) {
            if (roles.get(w) != Role.DECK_SURFACE) continue;
            Cell c = new Cell(w.x(), w.z());
            Write prev = deckTop.get(c);
            if (prev == null || w.y() > prev.y()) deckTop.put(c, w);
        }
        if (deckTop.isEmpty()) return;
        Map<String, String> verifiedSlabs = new HashMap<>();
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (var entry : deckTop.entrySet()) {
            Cell c = entry.getKey();
            Write surface = entry.getValue();
            boolean stepUp = false;
            for (int[] d : dirs) {
                Write neighbor = deckTop.get(new Cell(c.x() + d[0], c.z() + d[1]));
                if (neighbor != null && neighbor.y() == surface.y() + 1) {
                    stepUp = true;
                    break;
                }
            }
            if (!stepUp) continue;
            Pos slabPos = new Pos(c.x(), surface.y() + 1, c.z());
            if (occupied.contains(slabPos)) continue;
            String rawSlab = slabFor(surface.state());
            if (rawSlab == null) continue;
            String verified;
            try {
                verified = verifiedSlabs.computeIfAbsent(rawSlab, site::verifyDetailMaterial);
                site.checkColumn(slabPos.x(), slabPos.z(), slabPos.y(), slabPos.y() + 1);
            } catch (RuntimeException skip) {
                continue;
            }
            if (writes.size() >= SlabPlanner.MAX_WRITES) break;
            Write slab = new Write(slabPos.x(), slabPos.y(), slabPos.z(), verified);
            writes.add(slab);
            roles.put(slab, Role.DECK_SURFACE);
            occupied.add(slabPos);
        }
    }

    private static void appendPierFootings(SlabPlanner.Site site, Map<Role, String> palette,
                                           List<Write> writes, Map<Write, Role> roles,
                                           Set<Pos> occupied, ProbeBudget budget) {
        String pierMat = palette.get(Role.PIER);
        if (pierMat == null) return;
        Map<Cell, Integer> minPierY = new LinkedHashMap<>();
        for (Write w : writes) {
            if (roles.get(w) != Role.PIER) continue;
            Cell c = new Cell(w.x(), w.z());
            minPierY.merge(c, w.y(), Math::min);
        }
        if (minPierY.isEmpty()) return;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        Land land = site instanceof Land l ? l : null;
        for (var entry : minPierY.entrySet()) {
            Cell c = entry.getKey();
            int baseY = entry.getValue();
            for (int[] d : dirs) {
                Cell adj = new Cell(c.x() + d[0], c.z() + d[1]);
                if (minPierY.containsKey(adj)) continue;
                Pos footPos = new Pos(adj.x(), baseY, adj.z());
                if (occupied.contains(footPos)) continue;
                if (writes.size() >= SlabPlanner.MAX_WRITES) return;
                try {
                    if (land != null) {
                        budget.read(adj);
                        var sample = land.probe(adj, baseY);
                        if (sample.kind() == Kind.PROTECTED || sample.kind() == Kind.UNAVAILABLE) continue;
                        if (sample.kind() == Kind.AIR || sample.kind() == Kind.SUPPORT_GROUND) {
                            site.checkColumn(adj.x(), adj.z(), baseY, baseY + 1);
                        } else {
                            land.checkReachable(adj.x(), adj.z(), baseY);
                        }
                    } else {
                        site.checkColumn(adj.x(), adj.z(), baseY, baseY + 1);
                    }
                } catch (RuntimeException skip) {
                    continue;
                }
                Write foot = new Write(adj.x(), baseY, adj.z(), pierMat);
                writes.add(foot);
                roles.put(foot, Role.PIER);
                occupied.add(footPos);
            }
        }
    }

    private static void appendPortalAndCrownLights(Design design, BridgeDecor decor, SlabPlanner.Site site,
                                                   Map<Role, String> palette, List<Write> writes,
                                                   Map<Write, Role> roles, Set<Pos> occupied, ProbeBudget budget) {
        String lampState;
        try {
            lampState = site.verifyDetailMaterial(decor.resolvedLightMaterial());
        } catch (RuntimeException skip) {
            return;
        }
        String postMat = palette.getOrDefault(Role.DECK_BODY, "minecraft:stone_bricks");
        Land land = site instanceof Land l ? l : null;

        // 1. Bridgehead portal lamp posts at the 4 corners of the deck
        var a = design.alignment();
        if (a != null) {
            var path = BridgePath.construction(a, design.section().width());
            double lateral = Math.max(0.5, design.section().width() * 0.5 - 0.5);
            Map<Cell, Integer> deckTopY = new HashMap<>();
            for (Write w : writes) {
                if (roles.get(w) == Role.DECK_SURFACE) {
                    deckTopY.merge(new Cell(w.x(), w.z()), w.y(), Math::max);
                }
            }
            for (double station : new double[]{0.5, Math.max(0.5, path.length() - 0.5)}) {
                var frame = path.at(Math.clamp(station, 0, path.length()));
                for (double sign : new double[]{-1.0, 1.0}) {
                    double px = frame.point().x() - frame.tz() * lateral * sign;
                    double pz = frame.point().z() + frame.tx() * lateral * sign;
                    Cell corner = new Cell((int) Math.floor(px), (int) Math.floor(pz));
                    Integer surfaceY = deckTopY.get(corner);
                    if (surfaceY == null) continue;
                    int postY1 = surfaceY + 1;
                    int postY2 = surfaceY + 2;
                    int lampY = surfaceY + 3;
                    if (occupied.contains(new Pos(corner.x(), postY2, corner.z()))
                            || occupied.contains(new Pos(corner.x(), lampY, corner.z()))) continue;
                    if (writes.size() + 3 > SlabPlanner.MAX_WRITES) return;
                    try {
                        int checkFrom = occupied.contains(new Pos(corner.x(), postY1, corner.z())) ? postY2 : postY1;
                        site.checkColumn(corner.x(), corner.z(), checkFrom, lampY + 1);
                        if (land != null) {
                            for (int y = checkFrom; y <= lampY; y++) {
                                budget.read(corner);
                                var s = land.probe(corner, y);
                                if (s.kind() != Kind.AIR && s.kind() != Kind.SUPPORT_GROUND) {
                                    throw new IllegalArgumentException("clearance");
                                }
                            }
                        }
                    } catch (RuntimeException skip) {
                        continue;
                    }
                    if (!occupied.contains(new Pos(corner.x(), postY1, corner.z()))) {
                        Write p1 = new Write(corner.x(), postY1, corner.z(), postMat);
                        writes.add(p1);
                        roles.put(p1, Role.COVER_POST);
                        occupied.add(new Pos(corner.x(), postY1, corner.z()));
                    }
                    Write p2 = new Write(corner.x(), postY2, corner.z(), postMat);
                    writes.add(p2);
                    roles.put(p2, Role.COVER_POST);
                    occupied.add(new Pos(corner.x(), postY2, corner.z()));
                    Write lamp = new Write(corner.x(), lampY, corner.z(), lampState);
                    writes.add(lamp);
                    roles.put(lamp, Role.LIGHT);
                    occupied.add(new Pos(corner.x(), lampY, corner.z()));
                }
            }
        }

        // 2. Crown accent lights on tower tops and arch peaks
        int maxTowerY = Integer.MIN_VALUE;
        int maxArchY = Integer.MIN_VALUE;
        for (Write w : writes) {
            Role r = roles.get(w);
            if (r == Role.TOWER) maxTowerY = Math.max(maxTowerY, w.y());
            else if (r == Role.ARCH_RING) maxArchY = Math.max(maxArchY, w.y());
        }
        List<Pos> crownTargets = new ArrayList<>();
        if (maxTowerY != Integer.MIN_VALUE) {
            for (Write w : writes) {
                if (roles.get(w) == Role.TOWER && w.y() == maxTowerY) {
                    crownTargets.add(new Pos(w.x(), maxTowerY + 1, w.z()));
                }
            }
        } else if (maxArchY != Integer.MIN_VALUE && design.section().arch() != null && design.section().arch().through()) {
            for (Write w : writes) {
                if (roles.get(w) == Role.ARCH_RING && w.y() == maxArchY) {
                    crownTargets.add(new Pos(w.x(), maxArchY + 1, w.z()));
                }
            }
        }
        // Thin out adjacent crown lamps so we don't spam lamps across a wide arch rib
        Set<Cell> spaced = new HashSet<>();
        for (Pos p : crownTargets) {
            if (occupied.contains(p) || writes.size() >= SlabPlanner.MAX_WRITES) continue;
            Cell c = new Cell(p.x(), p.z());
            boolean near = false;
            for (Cell prev : spaced) {
                if (Math.abs(prev.x() - c.x()) + Math.abs(prev.z() - c.z()) <= 2) {
                    near = true;
                    break;
                }
            }
            if (near) continue;
            try {
                site.checkColumn(p.x(), p.z(), p.y(), p.y() + 1);
                if (land != null) {
                    budget.read(c);
                    if (land.probe(c, p.y()).kind() != Kind.AIR) continue;
                }
            } catch (RuntimeException skip) {
                continue;
            }
            Write lamp = new Write(p.x(), p.y(), p.z(), lampState);
            writes.add(lamp);
            roles.put(lamp, Role.LIGHT);
            occupied.add(p);
            spaced.add(c);
        }
    }
}
