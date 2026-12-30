package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.*;
import java.util.*;

/**
 * One-click architectural material themes that swap block materials across every active
 * bridge component without altering geometry, alignment, spans, or vertical profile.
 */
final class BridgeMaterialThemes {
    private BridgeMaterialThemes() {}

    record Theme(String id, String deckSurface, String deckBody, String girder,
                 String pier, String pierCap, String abutment,
                 String archRing, String archLink, String trussChord, String trussWeb, String trussCross,
                 String tower, String stay, String mainCable, String hanger, String anchorage,
                 String railing, String edgeBand, String coverPost, String coverRoof, String light) {}

    static final List<Theme> ALL = List.of(
        new Theme("modern_concrete",
            "minecraft:gray_concrete", "minecraft:smooth_stone", "minecraft:light_gray_concrete",
            "minecraft:light_gray_concrete", "minecraft:smooth_stone", "minecraft:stone_bricks",
            "minecraft:light_gray_concrete", "minecraft:gray_concrete",
            "minecraft:light_gray_concrete", "minecraft:gray_concrete", "minecraft:smooth_stone",
            "minecraft:white_concrete", "minecraft:iron_bars", "minecraft:gray_concrete", "minecraft:chain", "minecraft:smooth_stone",
            "minecraft:polished_andesite_wall", "minecraft:smooth_stone", "minecraft:white_concrete", "minecraft:light_gray_concrete", "minecraft:sea_lantern"),
        new Theme("industrial_steel",
            "minecraft:gray_concrete", "minecraft:deepslate_bricks", "minecraft:polished_blackstone_bricks",
            "minecraft:deepslate_bricks", "minecraft:polished_deepslate", "minecraft:deepslate_bricks",
            "minecraft:polished_blackstone_bricks", "minecraft:gray_concrete",
            "minecraft:polished_blackstone_bricks", "minecraft:gray_concrete", "minecraft:deepslate_bricks",
            "minecraft:deepslate_bricks", "minecraft:iron_bars", "minecraft:black_concrete", "minecraft:chain", "minecraft:polished_deepslate",
            "minecraft:deepslate_brick_wall", "minecraft:polished_deepslate", "minecraft:deepslate_bricks", "minecraft:deepslate_tiles", "minecraft:lantern"),
        new Theme("classic_masonry",
            "minecraft:smooth_stone", "minecraft:stone_bricks", "minecraft:stone_bricks",
            "minecraft:stone_bricks", "minecraft:polished_andesite", "minecraft:stone_bricks",
            "minecraft:stone_bricks", "minecraft:smooth_stone",
            "minecraft:stone_bricks", "minecraft:cobblestone", "minecraft:polished_andesite",
            "minecraft:stone_bricks", "minecraft:iron_bars", "minecraft:deepslate_bricks", "minecraft:chain", "minecraft:stone_bricks",
            "minecraft:stone_brick_wall", "minecraft:stone_bricks", "minecraft:stone_bricks", "minecraft:deepslate_tiles", "minecraft:lantern"),
        new Theme("red_steel",
            "minecraft:gray_concrete", "minecraft:stone_bricks", "minecraft:red_terracotta",
            "minecraft:stone_bricks", "minecraft:smooth_stone", "minecraft:stone_bricks",
            "minecraft:red_terracotta", "minecraft:gray_concrete",
            "minecraft:red_terracotta", "minecraft:gray_concrete", "minecraft:deepslate_bricks",
            "minecraft:red_terracotta", "minecraft:iron_bars", "minecraft:black_concrete", "minecraft:chain", "minecraft:stone_bricks",
            "minecraft:brick_wall", "minecraft:smooth_stone", "minecraft:red_terracotta", "minecraft:deepslate_tiles", "minecraft:lantern"),
        new Theme("timber",
            "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:dark_oak_planks",
            "minecraft:spruce_planks", "minecraft:dark_oak_planks", "minecraft:cobblestone",
            "minecraft:spruce_planks", "minecraft:oak_planks",
            "minecraft:spruce_planks", "minecraft:oak_planks", "minecraft:dark_oak_planks",
            "minecraft:dark_oak_planks", "minecraft:chain", "minecraft:dark_oak_planks", "minecraft:chain", "minecraft:cobblestone",
            "minecraft:oak_fence", "minecraft:spruce_planks", "minecraft:spruce_planks", "minecraft:dark_oak_planks", "minecraft:lantern"),
        new Theme("traditional_asian",
            "minecraft:spruce_planks", "minecraft:stone_bricks", "minecraft:red_concrete",
            "minecraft:stone_bricks", "minecraft:polished_deepslate", "minecraft:stone_bricks",
            "minecraft:stone_bricks", "minecraft:smooth_stone",
            "minecraft:red_concrete", "minecraft:spruce_planks", "minecraft:deepslate_bricks",
            "minecraft:red_concrete", "minecraft:iron_bars", "minecraft:deepslate_bricks", "minecraft:chain", "minecraft:stone_bricks",
            "minecraft:stone_brick_wall", "minecraft:stone_bricks", "minecraft:red_concrete", "minecraft:deepslate_tiles", "minecraft:lantern"),
        new Theme("minimal_white",
            "minecraft:smooth_quartz", "minecraft:white_concrete", "minecraft:quartz_block",
            "minecraft:white_concrete", "minecraft:smooth_quartz", "minecraft:smooth_quartz",
            "minecraft:white_concrete", "minecraft:light_gray_concrete",
            "minecraft:white_concrete", "minecraft:light_gray_concrete", "minecraft:quartz_block",
            "minecraft:white_concrete", "minecraft:iron_bars", "minecraft:light_gray_concrete", "minecraft:iron_bars", "minecraft:smooth_quartz",
            "minecraft:diorite_wall", "minecraft:smooth_quartz", "minecraft:quartz_block", "minecraft:white_concrete", "minecraft:sea_lantern")
    );

    static Theme byId(String id) {
        if (id == null) return null;
        for (Theme t : ALL) if (t.id().equals(id)) return t;
        return null;
    }

    static Section apply(Section s, Theme theme) {
        if (s == null || theme == null) return s;
        var materials = new EnumMap<Role, String>(Role.class);
        for (var entry : s.materials().entrySet()) {
            materials.put(entry.getKey(), materialForRole(entry.getKey(), theme, entry.getValue()));
        }
        SupportSpec support = s.support() == null ? null : new SupportSpec(
            s.support().mode(), s.support().preferredSpan(), s.support().type(),
            s.support().width(), s.support().depth(), s.support().spacing(),
            s.support().capWidth(), s.support().capDepth(), s.support().capHeight(),
            theme.pierCap(), theme.pier(), s.support().allowWater());
        AbutmentSpec abutment = s.abutment() == null ? null : new AbutmentSpec(
            s.abutment().placement(), s.abutment().type(), s.abutment().width(), s.abutment().depth(),
            theme.abutment(), s.abutment().wing(), s.abutment().step());
        ApproachSpec approach = s.approach() == null ? null : new ApproachSpec(
            s.approach().placement(), s.approach().length(), s.approach().widthMode(), s.approach().width(),
            s.approach().targetMode(), s.approach().targetElevation(),
            theme.deckSurface(), theme.abutment(), s.approach().paveSurface(), s.approach().allowExcavation());
        BridgeCrossSection cross = null;
        if (s.crossSection() != null) {
            var bands = new ArrayList<BridgeCrossSection.Band>(s.crossSection().bands().size());
            for (var band : s.crossSection().bands()) {
                String mat = switch (band.kind()) {
                    case EDGE, MEDIAN -> theme.edgeBand();
                    default -> theme.deckSurface();
                };
                bands.add(new BridgeCrossSection.Band(band.kind(), band.width(), mat));
            }
            String leftRail = s.crossSection().leftRailing() == null ? null : theme.railing();
            String rightRail = s.crossSection().rightRailing() == null ? null : theme.railing();
            var lights = s.crossSection().lights() == null ? null
                : new BridgeCrossSection.Lights(s.crossSection().lights().side(),
                    s.crossSection().lights().spacing(), theme.light());
            cross = new BridgeCrossSection(s.crossSection().use(), bands, leftRail, rightRail, lights);
        }
        BridgeCover cover = s.cover() == null ? null : new BridgeCover(
            s.cover().gabled(), s.cover().height(), s.cover().spacing(), s.cover().rise(),
            s.cover().walls(), theme.coverPost(), theme.coverRoof());
        BridgeDecor decor = s.decor() == null ? null : new BridgeDecor(
            s.decor().smoothGrade(), s.decor().pierFooting(), s.decor().portalLights(),
            s.decor().portalLights() ? theme.light() : s.decor().lightMaterial());
        return new Section(s.structure(), s.spanCount(), s.width(), s.thickness(),
            materials, s.box(), s.twin(), support, abutment, approach, cross,
            s.arch(), s.frame(), s.truss(), s.stay(), s.trestle(), cover, decor);
    }

    private static String materialForRole(Role role, Theme t, String fallback) {
        return switch (role) {
            case DECK_SURFACE -> t.deckSurface();
            case DECK_BODY -> t.deckBody();
            case MAIN_GIRDER, FRAME_LEG -> t.girder();
            case ARCH_RING -> t.archRing();
            case ARCH_LINK -> t.archLink();
            case TRUSS_CHORD -> t.trussChord();
            case TRUSS_WEB -> t.trussWeb();
            case TRUSS_CROSS -> t.trussCross();
            case TOWER -> t.tower();
            case STAY -> t.stay();
            case MAIN_CABLE -> t.mainCable();
            case HANGER -> t.hanger();
            case ANCHORAGE -> t.anchorage();
            case TRANSOM, BENT_POST -> t.pier();
            case BRACE -> t.pierCap();
            default -> fallback;
        };
    }
}
