package com.plot.plugin.bridge;

import java.util.*;
import java.util.regex.Pattern;

/** Immutable schema v1. X/Z and walking surface Y are in world blocks. */
public record BridgeProject(int schemaVersion, List<Design> bridges) {
    public BridgeProject {
        if (schemaVersion != 1) throw new IllegalArgumentException("schema");
        bridges = List.copyOf(bridges);
        var ids = new HashSet<UUID>();
        for (Design d : bridges) {
            if (!ids.add(d.id())) throw new IllegalArgumentException("duplicate_id");
        }
    }

    public static BridgeProject empty() {
        return new BridgeProject(1, List.of());
    }

    public BridgeProject add(Design design) {
        var copy = new ArrayList<>(bridges);
        copy.add(design);
        return new BridgeProject(schemaVersion, copy);
    }

    public BridgeProject remove(UUID id) {
        var copy = new ArrayList<>(bridges);
        if (!copy.removeIf(d -> d.id().equals(id))) throw new IllegalArgumentException("missing_id");
        return new BridgeProject(schemaVersion, copy);
    }

    public BridgeProject replace(Design next) {
        var copy = new ArrayList<>(bridges);
        for (int i = 0; i < copy.size(); i++) {
            Design old = copy.get(i);
            if (old.id().equals(next.id())) {
                if (next.revision() != Math.incrementExact(old.revision())) {
                    throw new IllegalArgumentException("revision");
                }
                copy.set(i, next);
                return new BridgeProject(schemaVersion, copy);
            }
        }
        throw new IllegalArgumentException("missing_id");
    }

    // Phase 0.1 design budget, in blocks. Runtime world bounds remain independent.
    public static final int MAX_SPANS = 4096;
    public static final int MAX_LENGTH = 65536;
    public static final int MAX_WIDTH = 1024;
    public static final int MAX_THICKNESS = 256;
    public static final int MAX_VOLUME = 8_000_000;
    public static final int NAME_BYTES = 511;

    public enum Space { WORLD_XZ }
    public enum Role {
        DECK_SURFACE, DECK_BODY, MAIN_GIRDER, PIER_CAP, PIER, ABUTMENT_BODY,
        APPROACH_SURFACE, APPROACH_FILL, APPROACH_CUT, RAILING, ARCH_RING, ARCH_LINK, FRAME_LEG, TRUSS_CHORD, TRUSS_WEB, TRUSS_CROSS, TOWER, STAY, MAIN_CABLE, HANGER, ANCHORAGE, TRANSOM, BENT_POST, BRACE, COVER_POST, ROOF, LIGHT, TRACK
    }
    public enum AbutmentPlacement { NONE, START, END, BOTH }
    /** Phase 1.3A.2: straight wall, wing wall, and stepped abutments. */
    public enum AbutmentType { STRAIGHT_WALL, WING_WALL, STEPPED }
    /** Phase 1.3A.3.1: optional bridgehead approach (design + read-only analysis). */
    public enum ApproachPlacement { NONE, START, END, BOTH }
    public enum ApproachWidthMode { INHERIT_DECK, CUSTOM, TAPERED }
    public enum ApproachTargetMode { AUTO_TERRAIN, MANUAL }

    /** Wing arms outward from the landward face (length/angle/thickness in blocks / degrees). */
    public record WingSpec(int length, double angleDeg, int thickness) {
        public static final WingSpec DEFAULTS = new WingSpec(6, 30, 1);
        public WingSpec {
            if (length < 2 || length > 16 || thickness < 1 || thickness > 3
                || !Double.isFinite(angleDeg) || angleDeg < 0 || angleDeg > 45)
                throw new IllegalArgumentException("wing");
        }
    }

    /** Longitudinal stepped platforms outward from the body (count / run / rise). */
    public record StepSpec(int count, int run, int rise) {
        public static final StepSpec DEFAULTS = new StepSpec(2, 3, 2);
        public StepSpec {
            if (count < 1 || count > 3 || run < 1 || run > 8 || rise < 1 || rise > 4)
                throw new IllegalArgumentException("step");
        }
    }

    public enum Structure {
        BEAM_SLAB, BEAM_BOX, BEAM_TWIN_GIRDER, ARCH, FRAME, TRUSS, STAYED, SUSPENSION, TRESTLE;

        public boolean straightLevelOnly() { return this == ARCH || this == FRAME || this == TRUSS || this == STAYED || this == SUSPENSION; }

        public List<Role> roles() {
            if (this == TRESTLE) return List.of(Role.DECK_SURFACE, Role.DECK_BODY, Role.TRANSOM, Role.BENT_POST, Role.BRACE);
            if (this == SUSPENSION) return List.of(Role.DECK_SURFACE, Role.DECK_BODY, Role.TOWER,
                Role.MAIN_CABLE, Role.HANGER, Role.ANCHORAGE);
            if (this == STAYED) return List.of(Role.DECK_SURFACE, Role.DECK_BODY, Role.TOWER, Role.STAY);
            if (this == TRUSS) return List.of(Role.DECK_SURFACE, Role.DECK_BODY, Role.TRUSS_CHORD, Role.TRUSS_WEB, Role.TRUSS_CROSS);
            if (this == FRAME) return List.of(Role.DECK_SURFACE, Role.DECK_BODY, Role.MAIN_GIRDER, Role.FRAME_LEG);
            if (this == ARCH) return List.of(Role.DECK_SURFACE, Role.DECK_BODY, Role.ARCH_RING, Role.ARCH_LINK);
            return this == BEAM_SLAB ? List.of(Role.DECK_SURFACE, Role.DECK_BODY)
                : List.of(Role.DECK_SURFACE, Role.DECK_BODY, Role.MAIN_GIRDER);
        }
    }

    public record Box(int width, int height, boolean hollow, int wall) {
        public Box {
            if (width < 1 || width > MAX_WIDTH) throw new IllegalArgumentException("box_width");
            if (height < 1 || height > MAX_THICKNESS) throw new IllegalArgumentException("girder_height");
            if (hollow ? wall < 1 || 2L * wall >= Math.min(width, height) : wall != 0)
                throw new IllegalArgumentException("wall");
        }
    }

    public record Twin(int spacing, int web, int flange, int height) {
        public Twin {
            if (height < 3 || height > MAX_THICKNESS) throw new IllegalArgumentException("twin_height");
            if (web < 1 || flange > MAX_WIDTH || flange <= web || (flange - web) % 2 != 0)
                throw new IllegalArgumentException("flange");
            if (spacing <= flange || spacing > MAX_WIDTH) throw new IllegalArgumentException("spacing");
        }
    }

    public record Alignment(Space space, double x1, double z1, double x2, double z2, BridgePath.Shape shape) {
        public Alignment(Space space, double x1, double z1, double x2, double z2) {
            this(space, x1, z1, x2, z2, null);
        }

        public Alignment reversed() {
            return new Alignment(space, x2, z2, x1, z1, shape == null ? null : shape.reversed());
        }

        public Alignment {
            double length = Math.hypot(x2 - x1, z2 - z1);
            if (shape != null) new BridgePath(new BridgePath.Point(x1, z1), new BridgePath.Point(x2, z2), shape, 0);
            if (space == null || !Double.isFinite(length) || length <= 0 || length > MAX_LENGTH) {
                throw new IllegalArgumentException("alignment");
            }
        }

        public double length() {
            return shape == null ? Math.hypot(x2 - x1, z2 - z1) : BridgePath.resolve(this, 0).length();
        }
    }

    private static final Pattern STATE = Pattern.compile(
        "[a-z0-9_.-]+:[a-z0-9_./-]+(?:\\[[a-z0-9_]+=[a-z0-9_-]+(?:,[a-z0-9_]+=[a-z0-9_-]+)*\\])?");

    static void checkState(String state) {
        if (state == null || !STATE.matcher(state).matches()) throw new IllegalArgumentException("material");
        int start = state.indexOf('[');
        if (start < 0) return;
        var keys = new HashSet<String>();
        for (String property : state.substring(start + 1, state.length() - 1).split(",")) {
            if (!keys.add(property.substring(0, property.indexOf('=')))) {
                throw new IllegalArgumentException("material");
            }
        }
    }

    static String canonicalState(String state) {
        checkState(state);
        int start = state.indexOf('[');
        if (start == -1) return state;
        String[] properties = state.substring(start + 1, state.length() - 1).split(",");
        Arrays.sort(properties);
        return state.substring(0, start + 1) + String.join(",", properties) + "]";
    }

    public enum Pier { SINGLE, DOUBLE, WALL, Y }
    public enum LayoutMode { AUTO, MANUAL }

    /** Absent on legacy sections. Manual count lives solely in Section.spanCount. */
    public record SupportSpec(LayoutMode mode, int preferredSpan, Pier type, int width, int depth,
                              int spacing, int capWidth, int capDepth, int capHeight,
                              String capMaterial, String pierMaterial, boolean allowWater) {
        public SupportSpec {
            if (mode == null || type == null || (mode == LayoutMode.AUTO
                ? preferredSpan < 1 || preferredSpan > MAX_LENGTH : preferredSpan != 0))
                throw new IllegalArgumentException("layout");
            if (width < 1 || depth < 1 || capWidth < width || capWidth > 64 ||
                capDepth < depth || capDepth > 32 || capHeight < 1 || capHeight > 16 ||
                (type == Pier.WALL && width <= depth) ||
                (type == Pier.DOUBLE ? spacing <= width || spacing > capWidth - width : spacing != 0))
                throw new IllegalArgumentException("pier_size");
            if (capMaterial == null || pierMaterial == null) throw new IllegalArgumentException("material");
        }

        public SupportSpec(LayoutMode mode, int preferredSpan, Pier type, int width, int depth,
                           int spacing, int capWidth, int capDepth, int capHeight,
                           String capMaterial, String pierMaterial) {
            this(mode, preferredSpan, type, width, depth, spacing, capWidth, capDepth, capHeight,
                capMaterial, pierMaterial, false);
        }
    }

    /**
     * Optional end abutments. Null or {@link AbutmentPlacement#NONE} means disabled.
     * Top Y comes from superstructure bearing (per-column for stepped); bottom Y from terrain.
     */
    public record AbutmentSpec(AbutmentPlacement placement, AbutmentType type, int width, int depth,
                               String material, WingSpec wing, StepSpec step) {
        public AbutmentSpec(AbutmentPlacement placement, AbutmentType type, int width, int depth,
                            String material) {
            this(placement, type, width, depth, material, null, null);
        }

        public AbutmentSpec {
            if (placement == null || type == null) throw new IllegalArgumentException("abutment");
            if (placement == AbutmentPlacement.NONE) {
                // Disabled: ignore type-specific extras.
            } else {
                if (width < 1 || width > 64 || depth < 1 || depth > 32)
                    throw new IllegalArgumentException("abutment_size");
                if (material == null) throw new IllegalArgumentException("material");
                checkState(material);
                switch (type) {
                    case STRAIGHT_WALL -> {
                        if (wing != null || step != null) throw new IllegalArgumentException("abutment_type");
                    }
                    case WING_WALL -> {
                        if (wing == null || step != null) throw new IllegalArgumentException("abutment_type");
                    }
                    case STEPPED -> {
                        if (step == null || wing != null) throw new IllegalArgumentException("abutment_type");
                    }
                }
            }
        }

        public boolean enabled() {
            return placement != AbutmentPlacement.NONE;
        }
    }

    /**
     * Optional bridgehead approach. Null or {@link ApproachPlacement#NONE} means disabled.
     * Phase 1.3A.3.2A: formal pave + limited fill when enabled.
     * {@code allowExcavation} enables formal limited excavation; admitted cuts are constructible and undoable.
     */
    public record ApproachSpec(ApproachPlacement placement, int length, ApproachWidthMode widthMode,
                               Integer width, ApproachTargetMode targetMode, Double targetElevation,
                               String surfaceMaterial, String fillMaterial, Boolean paveSurface,
                               Boolean allowExcavation) {
        public static final ApproachSpec DEFAULTS = new ApproachSpec(
            ApproachPlacement.NONE, 12, ApproachWidthMode.INHERIT_DECK, null,
            ApproachTargetMode.AUTO_TERRAIN, null, null, null, true, false);

        /** Compat ctor — pave on, excavate off, inherit materials. */
        public ApproachSpec(ApproachPlacement placement, int length, ApproachWidthMode widthMode,
                            Integer width, ApproachTargetMode targetMode, Double targetElevation) {
            this(placement, length, widthMode, width, targetMode, targetElevation, null, null, true, false);
        }

        /** Compat ctor — excavate off. */
        public ApproachSpec(ApproachPlacement placement, int length, ApproachWidthMode widthMode,
                            Integer width, ApproachTargetMode targetMode, Double targetElevation,
                            String surfaceMaterial, String fillMaterial, Boolean paveSurface) {
            this(placement, length, widthMode, width, targetMode, targetElevation,
                surfaceMaterial, fillMaterial, paveSurface, false);
        }

        public ApproachSpec {
            if (paveSurface == null) paveSurface = true;
            if (allowExcavation == null) allowExcavation = false;
            if (placement == null || widthMode == null || targetMode == null)
                throw new IllegalArgumentException("approach");
            if (placement == ApproachPlacement.NONE) {
                // Disabled: ignore extras.
            } else {
                if (length < 4 || length > 32) throw new IllegalArgumentException("approach_length");
                if (widthMode != ApproachWidthMode.INHERIT_DECK) {
                    if (width == null || width < 1 || width > MAX_WIDTH)
                        throw new IllegalArgumentException("approach_width");
                } else if (width != null) {
                    throw new IllegalArgumentException("approach_width");
                }
                if (targetMode == ApproachTargetMode.MANUAL) {
                    if (targetElevation == null || !Double.isFinite(targetElevation))
                        throw new IllegalArgumentException("approach_target");
                } else if (targetElevation != null) {
                    throw new IllegalArgumentException("approach_target");
                }
            }
        }

        public boolean enabled() {
            return placement != ApproachPlacement.NONE;
        }

        /** Effective pave flag (null/true → pave). */
        public boolean shouldPave() {
            return paveSurface == null || paveSurface;
        }

        /** Analysis-only excavation admission (null/false → off). */
        public boolean allowsExcavationAnalysis() {
            return allowExcavation != null && allowExcavation;
        }

        public int resolvedWidth(double deckWidth) {
            if (!enabled()) return 0;
            if (widthMode != ApproachWidthMode.INHERIT_DECK) return width;
            return Math.max(1, (int) Math.round(deckWidth));
        }
    }

    public record Section(Structure structure, int spanCount, double bandWidth, double thickness,
                          Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                          AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection,
                          BridgeArch arch, BridgeFrame frame, BridgeTruss truss, BridgeStay stay, BridgeTrestle trestle,
                          BridgeCover cover, BridgeDecor decor) {
        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection,
                       BridgeArch arch, BridgeFrame frame, BridgeTruss truss, BridgeStay stay, BridgeTrestle trestle,
                       BridgeCover cover) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, crossSection, arch, frame, truss, stay, trestle, cover, null);
        }
        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection,
                       BridgeArch arch, BridgeFrame frame, BridgeTruss truss, BridgeStay stay, BridgeTrestle trestle) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, crossSection, arch, frame, truss, stay, trestle, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection,
                       BridgeArch arch, BridgeFrame frame, BridgeTruss truss, BridgeStay stay) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, crossSection, arch, frame, truss, stay, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection,
                       BridgeArch arch, BridgeFrame frame, BridgeTruss truss) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, crossSection, arch, frame, truss, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection,
                       BridgeArch arch, BridgeFrame frame) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, crossSection, arch, frame, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection, BridgeArch arch) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, crossSection, arch, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach, BridgeCrossSection crossSection) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, crossSection, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment, ApproachSpec approach) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support,
                abutment, approach, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support,
                       AbutmentSpec abutment) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support, abutment, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin, SupportSpec support) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, support, null, null);
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness,
                       Map<Role, String> materials, Box box, Twin twin) {
            this(structure, spanCount, bandWidth, thickness, materials, box, twin, null, null, null);
        }

        public int spans(Alignment a) {
            if (support == null || support.mode() == LayoutMode.MANUAL) return spanCount;
            if (a == null) return 1;
            double length;
            try {
                length = BridgePath.constructionLength(a, width());
            } catch (IllegalArgumentException invalid) {
                // Keep invalid drafts loadable. BridgePlanner validates before creating any sweeps.
                length = a.length();
            }
            return Math.max(1, (int) Math.round(length / support.preferredSpan()));
        }

        public Section(Structure structure, int spanCount, double bandWidth, double thickness, Map<Role, String> materials) {
            this(structure, spanCount, bandWidth, thickness, materials, null, null);
        }

        public Section {
            if (decor != null && decor.isEmpty()) decor = null;
            if (crossSection != null && crossSection.width() != bandWidth)
                throw new IllegalArgumentException("width");
            if (support != null && support.mode() == LayoutMode.AUTO && spanCount != 1)
                throw new IllegalArgumentException("layout");
            if (structure == null) throw new IllegalArgumentException("structure");
            if (spanCount < 1 || spanCount > MAX_SPANS) throw new IllegalArgumentException("spans");
            if (!Double.isFinite(bandWidth) || bandWidth <= 0 || bandWidth > MAX_WIDTH) throw new IllegalArgumentException("width");
            if (!Double.isFinite(thickness) || thickness <= 0 || thickness > MAX_THICKNESS) throw new IllegalArgumentException("thickness");
            materials = Map.copyOf(materials);
            if ((structure == Structure.TRESTLE) != (trestle != null)) throw new IllegalArgumentException("structure");
            if ((structure == Structure.STAYED || structure == Structure.SUSPENSION) != (stay != null)
                    || (structure == Structure.SUSPENSION) != (stay != null && stay.suspension() != null)) throw new IllegalArgumentException("structure");
            if ((structure == Structure.TRUSS) != (truss != null)) throw new IllegalArgumentException("structure");
            if ((structure == Structure.FRAME) != (frame != null)) throw new IllegalArgumentException("structure");
            if ((structure == Structure.ARCH) != (arch != null)) throw new IllegalArgumentException("structure");
            if ((structure == Structure.BEAM_BOX) != (box != null)
                    || (structure == Structure.BEAM_TWIN_GIRDER) != (twin != null))
                throw new IllegalArgumentException("structure");
            if (box != null && box.width() + 2 > bandWidth) throw new IllegalArgumentException("box_width");
            if (twin != null && twin.spacing() + twin.flange() > bandWidth)
                throw new IllegalArgumentException("spacing");
            if (materials.size() != structure.roles().size()) throw new IllegalArgumentException("material");
            for (Role role : structure.roles()) checkState(materials.get(role));
            if (abutment != null && abutment.enabled() && abutment.width() > bandWidth)
                throw new IllegalArgumentException("abutment_size");
            if (approach != null && approach.enabled() && approach.widthMode() != ApproachWidthMode.INHERIT_DECK
                && approach.width() > bandWidth)
                throw new IllegalArgumentException("approach_width");
        }

        public int girderHeight() {
            if (trestle != null) return trestle.height() + trestle.beamDepth();
            if (truss != null) return truss.belowDeck();
            if (frame != null) return frame.belowDeck();
            if (arch != null) return arch.belowDeck();
            return box != null ? box.height() : twin != null ? twin.height() : 0;
        }

        public double width() {
            return bandWidth;
        }
    }

    public record Preset(String id, Section section) {
        public Preset {
            if (id == null || id.isBlank() || section == null) throw new IllegalArgumentException("preset");
        }
    }

    public static Map<String, Section> registry(Preset... presets) {
        var result = new HashMap<String, Section>();
        for (Preset p : presets) {
            if (result.putIfAbsent(p.id(), p.section()) != null) throw new IllegalArgumentException("duplicate_preset");
        }
        return Map.copyOf(result);
    }

    public static final String SLAB = "bridge.beam.slab_v1";
    public static final String BOX = "bridge.beam.box_girder_v1";
    public static final String TWIN = "bridge.beam.twin_girder_v1";
    public static final String RAIL_BED = "bridge.beam.rail_bed_v1";
    public static final String RAIL_TRACK = "bridge.beam.rail_track_v1";
    public static final String FOOT = "bridge.beam.foot_v1";
    public static final String WALL = "bridge.beam.wall_v1";
    public static final String CASTLE = "bridge.beam.castle_v1";
    public static final String HIGHWAY_VIADUCT = "bridge.beam.highway_viaduct_v1";
    public static final String TWIN_STEPPED = "bridge.beam.twin_stepped_v1";
    public static final String CASTLE_GATE = "bridge.beam.castle_gate_v1";
    public static final List<String> BEAM_PRESETS = List.of(
        SLAB, BOX, TWIN, RAIL_BED, RAIL_TRACK, FOOT, WALL, CASTLE, HIGHWAY_VIADUCT, TWIN_STEPPED, CASTLE_GATE);

    public static final String STONE_ARCH = "bridge.arch.stone_v1";
    public static final String OPEN_ARCH = "bridge.arch.open_v1";
    public static final String RIB_ARCH = "bridge.arch.rib_v1";
    public static final String THROUGH_ARCH = "bridge.arch.through_v1";
    public static final String SKY_ARCH = "bridge.arch.sky_arch";
    public static final String ROMAN_VIADUCT = "bridge.arch.viaduct_v1";
    public static final String GARDEN_ARCH = "bridge.arch.garden_v1";
    public static final List<String> ARCH_PRESETS = List.of(
        STONE_ARCH, OPEN_ARCH, RIB_ARCH, THROUGH_ARCH, SKY_ARCH, ROMAN_VIADUCT, GARDEN_ARCH);

    private static Section skyArch() {
        var arch = new BridgeArch(BridgeArch.Shape.SEMI_ELLIPSE, BridgeArch.Web.SOLID, 6, 2, 7, false, 5);
        return new Section(Structure.ARCH, 1, 7, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:stone_bricks", Role.DECK_BODY, "minecraft:deepslate_bricks",
                Role.ARCH_RING, "minecraft:polished_deepslate", Role.ARCH_LINK, "minecraft:stone_bricks"),
            null, null, null, null, null, null, arch);
    }

    private static Section romanViaduct() {
        var arch = new BridgeArch(BridgeArch.Shape.PARABOLA, BridgeArch.Web.SOLID, 5, 2, 9, false, 5);
        var supports = new SupportSpec(LayoutMode.MANUAL, 0, Pier.WALL, 7, 2, 0, 9, 2, 1,
            "minecraft:stone_bricks", "minecraft:polished_deepslate", true);
        return new Section(Structure.ARCH, 2, 9, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:smooth_stone", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.ARCH_RING, "minecraft:stone_bricks", Role.ARCH_LINK, "minecraft:smooth_stone"),
            null, null, supports,
            new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 9, 2,
                "minecraft:stone_bricks"),
            null, null, arch);
    }

    private static Section gardenArch() {
        var arch = new BridgeArch(BridgeArch.Shape.PARABOLA, BridgeArch.Web.SOLID, 5, 1, 7, false, 5);
        return new Section(Structure.ARCH, 1, 7, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:spruce_planks", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.ARCH_RING, "minecraft:stone_bricks", Role.ARCH_LINK, "minecraft:smooth_stone"),
            null, null, null,
            new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 7, 2,
                "minecraft:stone_bricks"),
            null, null, arch);
    }

    private static Section railTrackBridge() {
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:stone_bricks");
        var ballast = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 5, "minecraft:gravel");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.RAIL_TRACK, List.of(edge, ballast, edge),
            "minecraft:stone_brick_wall", "minecraft:stone_brick_wall");
        var support = new SupportSpec(LayoutMode.AUTO, 14, Pier.SINGLE, 2, 2, 0, 7, 2, 1,
            "minecraft:stone_bricks", "minecraft:polished_andesite", true);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.WING_WALL, 7, 2,
            "minecraft:stone_bricks", WingSpec.DEFAULTS, null);
        return new Section(Structure.BEAM_SLAB, 1, 7, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:gravel", Role.DECK_BODY, "minecraft:stone_bricks"),
            null, null, support, abut, null, cross);
    }

    private static Section highwayViaduct() {
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:light_gray_concrete");
        var walk = new BridgeCrossSection.Band(BridgeCrossSection.Kind.WALK, 1, "minecraft:smooth_stone");
        var road = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 7, "minecraft:gray_concrete");
        var lights = new BridgeCrossSection.Lights(BridgeCrossSection.LightsSide.BOTH, 12, "minecraft:sea_lantern");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD,
            List.of(edge, walk, road, walk, edge), "minecraft:iron_bars", "minecraft:iron_bars", lights);
        var support = new SupportSpec(LayoutMode.AUTO, 16, Pier.Y, 2, 2, 0, 11, 2, 1,
            "minecraft:light_gray_concrete", "minecraft:gray_concrete", true);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.WING_WALL, 11, 2,
            "minecraft:gray_concrete", WingSpec.DEFAULTS, null);
        return new Section(Structure.BEAM_BOX, 1, 11, 2, BEAM_MATERIALS, new Box(7, 4, true, 1), null,
            support, abut, null, cross);
    }

    private static Section twinSteppedViaduct() {
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:smooth_stone");
        var road = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 9, "minecraft:gray_concrete");
        var lights = new BridgeCrossSection.Lights(BridgeCrossSection.LightsSide.ALTERNATE, 10, "minecraft:lantern");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD,
            List.of(edge, road, edge), "minecraft:iron_bars", "minecraft:iron_bars", lights);
        var support = new SupportSpec(LayoutMode.AUTO, 16, Pier.DOUBLE, 2, 2, 5, 11, 2, 1,
            "minecraft:smooth_stone", "minecraft:gray_concrete", true);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STEPPED, 11, 2,
            "minecraft:stone_bricks", null, StepSpec.DEFAULTS);
        return new Section(Structure.BEAM_TWIN_GIRDER, 1, 11, 2, BEAM_MATERIALS, null, new Twin(6, 1, 3, 4),
            support, abut, null, cross);
    }

    private static Section castleGateBridge() {
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:polished_deepslate");
        var passage = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 7, "minecraft:cobblestone");
        var lights = new BridgeCrossSection.Lights(BridgeCrossSection.LightsSide.BOTH, 10, "minecraft:lantern");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD, List.of(edge, passage, edge),
            "minecraft:stone_brick_wall", "minecraft:stone_brick_wall", lights);
        var support = new SupportSpec(LayoutMode.AUTO, 14, Pier.WALL, 7, 2, 0, 9, 2, 1,
            "minecraft:deepslate_bricks", "minecraft:polished_deepslate", true);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.WING_WALL, 9, 2,
            "minecraft:deepslate_bricks", WingSpec.DEFAULTS, null);
        return new Section(Structure.BEAM_SLAB, 1, 9, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:cobblestone", Role.DECK_BODY, "minecraft:deepslate_bricks"),
            null, null, support, abut, null, cross, null, null, null, null, null, null,
            new BridgeDecor(false, true, true, "minecraft:lantern"));
    }

    private static Section castleBridge() {
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:polished_deepslate");
        var passage = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 7, "minecraft:cobblestone");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD, List.of(edge, passage, edge),
            "minecraft:stone_brick_wall", "minecraft:stone_brick_wall");
        var support = new SupportSpec(LayoutMode.AUTO, 14, Pier.WALL, 7, 2, 0, 9, 2, 1,
            "minecraft:deepslate_bricks", "minecraft:polished_deepslate", true);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 9, 2,
            "minecraft:deepslate_bricks");
        return new Section(Structure.BEAM_SLAB, 1, 9, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:cobblestone", Role.DECK_BODY, "minecraft:deepslate_bricks"),
            null, null, support, abut, null, cross, null, null, null, null, null, null,
            new BridgeDecor(false, true, false, null));
    }

    private static Section arch(BridgeArch.Shape shape, BridgeArch.Web web, int ribWidth, boolean paired) {
        var arch = new BridgeArch(shape, web, 7, 2, ribWidth, paired, 5);
        String ring = web == BridgeArch.Web.SOLID ? "minecraft:stone_bricks" : "minecraft:light_gray_concrete";
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 9, 2, "minecraft:stone_bricks");
        return new Section(Structure.ARCH, 1, 9, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:smooth_stone", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.ARCH_RING, ring, Role.ARCH_LINK, "minecraft:gray_concrete"),
            null, null, null, abut, null, null, arch);
    }

    public static final String STRAIGHT_FRAME = "bridge.frame.straight_v1";
    public static final String V_FRAME = "bridge.frame.v_v1";
    public static final String PORTAL_FRAME = "bridge.frame.portal_v1";
    public static final List<String> FRAME_PRESETS = List.of(STRAIGHT_FRAME, V_FRAME, PORTAL_FRAME);

    private static Section frame(BridgeFrame.Kind kind) {
        boolean portal = kind == BridgeFrame.Kind.PORTAL;
        var frame = new BridgeFrame(kind, 1, 3, 6, 6, 2, 2, kind == BridgeFrame.Kind.STRAIGHT ? 0 : 6);
        var supports = new SupportSpec(LayoutMode.MANUAL, 0, portal ? Pier.DOUBLE : Pier.SINGLE,
            2, 2, portal ? 6 : 0, portal ? 9 : 4, 2, 1,
            "minecraft:stone_bricks", "minecraft:gray_concrete", true);
        return new Section(Structure.FRAME, 2, 11, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:smooth_stone", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.MAIN_GIRDER, "minecraft:light_gray_concrete", Role.FRAME_LEG, "minecraft:gray_concrete"),
            null, null, supports, new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL,
                11, 2, "minecraft:stone_bricks"), null, null, null, frame);
    }

    public static final String WARREN = "bridge.truss.warren_v1";
    public static final String DECK_WARREN = "bridge.truss.deck_warren_v1";
    public static final String PRATT = "bridge.truss.pratt_v1";
    public static final String HOWE = "bridge.truss.howe_v1";
    public static final String STEEL_RAIL_TRUSS = "bridge.truss.steel_rail_v1";
    public static final List<String> TRUSS_PRESETS = List.of(WARREN, DECK_WARREN, PRATT, HOWE, STEEL_RAIL_TRUSS);

    private static Section truss(BridgeTruss.Pattern pattern, BridgeTruss.Placement placement,
                                 int height, String chord, String web, String cross) {
        var truss = new BridgeTruss(pattern, placement, height, 6, 1, 1, true);
        var abut = new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL,
            11, 2, "minecraft:stone_bricks");
        return new Section(Structure.TRUSS, 1, 11, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:smooth_stone", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.TRUSS_CHORD, chord, Role.TRUSS_WEB, web, Role.TRUSS_CROSS, cross),
            null, null, null, abut, null, null, null, null, truss);
    }

    public static final List<String> STAY_PRESETS = List.of("bridge.stay.fan", "bridge.stay.semi",
        "bridge.stay.central", "bridge.stay.harp", "bridge.stay.sea",
        "bridge.stay.diamond", "bridge.stay.inverted_y", "bridge.stay.pedestrian");

    private static Preset diamondStayed() {
        var lane = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 5, "minecraft:gray_concrete");
        var margin = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 3, "minecraft:smooth_stone");
        var lights = new BridgeCrossSection.Lights(BridgeCrossSection.LightsSide.BOTH, 14, "minecraft:sea_lantern");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD, List.of(margin, lane, margin),
            "minecraft:iron_bars", "minecraft:iron_bars", lights);
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 3, 0, 11, 3, 1,
            "minecraft:smooth_stone", "minecraft:gray_concrete", true);
        return new Preset("bridge.stay.diamond", new Section(Structure.STAYED, 3, 11, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:gray_concrete", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.TOWER, "minecraft:white_concrete", Role.STAY, "minecraft:iron_bars"),
            null, null, support, new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.WING_WALL,
                11, 2, "minecraft:stone_bricks", WingSpec.DEFAULTS, null), null, cross, null, null, null,
            new BridgeStay(BridgeStay.Tower.DIAMOND, BridgeStay.Pattern.FAN, 20, 3)));
    }

    private static Preset invertedYStayed() {
        var lane = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 5, "minecraft:gray_concrete");
        var margin = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 3, "minecraft:light_gray_concrete");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD, List.of(margin, lane, margin),
            "minecraft:iron_bars", "minecraft:iron_bars");
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 3, 0, 11, 3, 1,
            "minecraft:light_gray_concrete", "minecraft:gray_concrete", true);
        return new Preset("bridge.stay.inverted_y", new Section(Structure.STAYED, 3, 11, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:gray_concrete", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.TOWER, "minecraft:light_gray_concrete", Role.STAY, "minecraft:iron_bars"),
            null, null, support, new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL,
                11, 2, "minecraft:stone_bricks"), null, cross, null, null, null,
            new BridgeStay(BridgeStay.Tower.INVERTED_Y, BridgeStay.Pattern.SEMI, 22, 3)));
    }

    private static Preset pedestrianStayed() {
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:spruce_planks");
        var walk = new BridgeCrossSection.Band(BridgeCrossSection.Kind.WALK, 2, "minecraft:oak_planks");
        var median = new BridgeCrossSection.Band(BridgeCrossSection.Kind.MEDIAN, 3, "minecraft:stone_bricks");
        var lights = new BridgeCrossSection.Lights(BridgeCrossSection.LightsSide.ALTERNATE, 12, "minecraft:lantern");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.FOOT,
            List.of(edge, walk, median, walk, edge), "minecraft:oak_fence", "minecraft:oak_fence", lights);
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 2, 2, 0, 9, 2, 1,
            "minecraft:stone_bricks", "minecraft:gray_concrete", true);
        return new Preset("bridge.stay.pedestrian", new Section(Structure.STAYED, 2, 9, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:oak_planks", Role.DECK_BODY, "minecraft:spruce_planks",
                Role.TOWER, "minecraft:white_concrete", Role.STAY, "minecraft:iron_bars"),
            null, null, support, new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL,
                9, 2, "minecraft:stone_bricks"), null, cross, null, null, null,
            new BridgeStay(BridgeStay.Tower.SINGLE, BridgeStay.Pattern.FAN, 14, 4)));
    }

    private static Preset seaStayed() {
        var lane = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, 5, "minecraft:gray_concrete");
        var margin = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 3, "minecraft:smooth_stone");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD, List.of(margin, lane, margin));
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 3, 0, 11, 3, 1,
            "minecraft:smooth_stone", "minecraft:stone_bricks", true);
        return new Preset("bridge.stay.sea", new Section(Structure.STAYED, 2, 11, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:gray_concrete", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.TOWER, "minecraft:white_concrete", Role.STAY, "minecraft:iron_bars"),
            null, null, support, null, null, cross, null, null, null,
            new BridgeStay(BridgeStay.Tower.A, BridgeStay.Pattern.FAN, 18, 4)));
    }

    private static Preset stayed(int index, BridgeStay.Tower tower, BridgeStay.Pattern pattern) {
        boolean center = tower == BridgeStay.Tower.SINGLE;
        var lane = new BridgeCrossSection.Band(BridgeCrossSection.Kind.TRAVEL, center ? 4 : 5, "minecraft:smooth_stone");
        var margin = new BridgeCrossSection.Band(center ? BridgeCrossSection.Kind.MEDIAN : BridgeCrossSection.Kind.EDGE,
            3, "minecraft:stone_bricks");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.ROAD,
            center ? List.of(lane, margin, lane) : List.of(margin, lane, margin));
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 3, 0, 11, 3, 1,
            "minecraft:stone_bricks", "minecraft:gray_concrete", true);
        return new Preset(STAY_PRESETS.get(index), new Section(Structure.STAYED, center ? 2 : 3, 11, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:smooth_stone", Role.DECK_BODY, "minecraft:stone_bricks",
                Role.TOWER, "minecraft:light_gray_concrete", Role.STAY, "minecraft:iron_bars"),
            null, null, support, new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL,
                11, 2, "minecraft:stone_bricks"), null, cross, null, null, null,
            new BridgeStay(tower, pattern, 16, 3)));
    }

    public static final List<String> SUSPENSION_PRESETS = List.of("bridge.suspension.classic",
        "bridge.suspension.road", "bridge.suspension.foot", "bridge.suspension.golden",
        "bridge.suspension.canyon", "bridge.suspension.foot_railed");

    private static Preset footSuspensionRailed() {
        var margin = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 3, "minecraft:spruce_planks");
        var lane = new BridgeCrossSection.Band(BridgeCrossSection.Kind.WALK, 3, "minecraft:oak_planks");
        var lights = new BridgeCrossSection.Lights(BridgeCrossSection.LightsSide.ALTERNATE, 12, "minecraft:lantern");
        var cross = new BridgeCrossSection(BridgeCrossSection.Use.FOOT,
            List.of(margin, lane, margin), "minecraft:oak_fence", "minecraft:oak_fence", lights);
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 3, 0, 9, 3, 1,
            "minecraft:stone_bricks", "minecraft:gray_concrete", true);
        return new Preset("bridge.suspension.foot_railed", new Section(Structure.SUSPENSION, 3, 9, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:oak_planks", Role.DECK_BODY, "minecraft:spruce_planks",
                Role.TOWER, "minecraft:spruce_planks",
                Role.MAIN_CABLE, "minecraft:deepslate_bricks", Role.HANGER, "minecraft:chain",
                Role.ANCHORAGE, "minecraft:stone_bricks"), null, null, support,
            new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, 9, 3,
                "minecraft:stone_bricks"), null, cross, null, null, null,
            new BridgeStay(BridgeStay.Tower.H, BridgeStay.Pattern.FAN, 12, 0,
                new BridgeSuspension(3, 3, 2, 1, 1))));
    }

    private static Preset suspension(int index, int width, int thickness, int height, int sag, int spacing,
                                     boolean foot, String surface, String towerMat, String cableMat, String anchorMat) {
        var margin = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 3,
            foot ? "minecraft:spruce_planks" : "minecraft:stone_bricks");
        var lane = new BridgeCrossSection.Band(foot ? BridgeCrossSection.Kind.WALK : BridgeCrossSection.Kind.TRAVEL,
            width - 6, surface);
        var cross = new BridgeCrossSection(foot ? BridgeCrossSection.Use.FOOT : BridgeCrossSection.Use.ROAD,
            List.of(margin, lane, margin));
        var support = new SupportSpec(LayoutMode.MANUAL, 0, Pier.SINGLE, 3, 3, 0, width, 3, 1,
            "minecraft:stone_bricks", "minecraft:gray_concrete", true);
        return new Preset(SUSPENSION_PRESETS.get(index), new Section(Structure.SUSPENSION, 3, width, thickness,
            Map.of(Role.DECK_SURFACE, surface, Role.DECK_BODY, "minecraft:stone_bricks",
                Role.TOWER, towerMat,
                Role.MAIN_CABLE, cableMat, Role.HANGER, "minecraft:chain",
                Role.ANCHORAGE, anchorMat), null, null, support,
            new AbutmentSpec(AbutmentPlacement.BOTH, AbutmentType.STRAIGHT_WALL, width, 3,
                "minecraft:stone_bricks"), null, cross, null, null, null,
            new BridgeStay(BridgeStay.Tower.H, BridgeStay.Pattern.FAN, height, 0,
                new BridgeSuspension(sag, spacing, foot ? 2 : 3, foot ? 1 : 2, foot ? 1 : 2))));
    }

    public static final List<String> TRESTLE_PRESETS = List.of("bridge.trestle.wood",
        "bridge.trestle.industrial", "bridge.trestle.lake", "bridge.trestle.low_boardwalk");

    private static Preset lowBoardwalk() {
        var support = new SupportSpec(LayoutMode.AUTO, 6, Pier.DOUBLE, 1, 1, 4, 6, 2, 1,
            "minecraft:spruce_planks", "minecraft:spruce_planks", true);
        return new Preset("bridge.trestle.low_boardwalk", new Section(Structure.TRESTLE, 1, 7, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:oak_planks", Role.DECK_BODY, "minecraft:spruce_planks",
                Role.TRANSOM, "minecraft:spruce_planks", Role.BENT_POST, "minecraft:spruce_planks",
                Role.BRACE, "minecraft:spruce_planks"),
            null, null, support, null, null, null, null, null, null, null,
            new BridgeTrestle(BridgeTrestle.Brace.NONE, 3, 1)));
    }

    private static Preset trestle(int index, int width, int interval, BridgeTrestle.Brace brace) {
        String material = index == 1 ? "minecraft:gray_concrete" : "minecraft:oak_planks";
        var support = new SupportSpec(LayoutMode.AUTO, interval, Pier.DOUBLE, 1, 1, width - 3, width - 1, 2, 1,
            material, material, true);
        return new Preset(TRESTLE_PRESETS.get(index), new Section(Structure.TRESTLE, 1, width, 2,
            Map.of(Role.DECK_SURFACE, index == 1 ? "minecraft:smooth_stone" : "minecraft:oak_planks",
                Role.DECK_BODY, material, Role.TRANSOM, material, Role.BENT_POST, material,
                Role.BRACE, index == 1 ? "minecraft:light_gray_concrete" : "minecraft:spruce_planks"),
            null, null, support, null, null, null, null, null, null, null,
            new BridgeTrestle(brace, index == 1 ? 7 : 5, 1)));
    }

    public static final List<String> COVER_PRESETS = List.of("bridge.cover.wood", "bridge.cover.stone",
        "bridge.cover.modern", "bridge.cover.chinese", "bridge.cover.skybridge", "bridge.cover.glass_atrium");

    private static Preset glassAtrium() {
        var cover = new BridgeCover(true, 4, 4, 2, true,
            "minecraft:light_blue_stained_glass_pane", "minecraft:light_blue_stained_glass");
        var support = new SupportSpec(LayoutMode.AUTO, 12, Pier.SINGLE, 2, 2, 0, 7, 2, 1,
            "minecraft:smooth_quartz", "minecraft:light_gray_concrete", true);
        return new Preset("bridge.cover.glass_atrium", new Section(Structure.BEAM_SLAB, 1, 7, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:smooth_quartz", Role.DECK_BODY, "minecraft:light_gray_concrete"),
            null, null, support, null, null, null, null, null, null, null, null, cover));
    }

    private static Preset chineseCovered() {
        var cover = new BridgeCover(true, 4, 4, 3, false,
            "minecraft:red_concrete", "minecraft:deepslate_tiles");
        var support = new SupportSpec(LayoutMode.AUTO, 12, Pier.DOUBLE, 1, 1, 5, 9, 2, 1,
            "minecraft:stone_bricks", "minecraft:stone_bricks", true);
        return new Preset("bridge.cover.chinese", new Section(Structure.BEAM_SLAB, 1, 9, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:spruce_planks", Role.DECK_BODY, "minecraft:stone_bricks"),
            null, null, support, null, null, null, null, null, null, null, null, cover));
    }

    private static Preset glassSkybridge() {
        var cover = new BridgeCover(false, 4, 4, 0, true,
            "minecraft:light_blue_stained_glass_pane", "minecraft:quartz_block");
        return new Preset("bridge.cover.skybridge", new Section(Structure.BEAM_SLAB, 1, 7, 2,
            Map.of(Role.DECK_SURFACE, "minecraft:smooth_quartz", Role.DECK_BODY, "minecraft:light_gray_concrete"),
            null, null, null, null, null, null, null, null, null, null, null, cover));
    }

    private static Preset covered(int index) {
        boolean modern = index == 2;
        var cover = new BridgeCover(!modern, modern ? 5 : 4, modern ? 6 : 5, modern ? 0 : 2, index == 1,
            index == 0 ? "minecraft:oak_planks" : "minecraft:stone_bricks",
            modern ? "minecraft:light_gray_concrete" : "minecraft:spruce_planks");
        return new Preset(COVER_PRESETS.get(index), new Section(Structure.BEAM_SLAB, 1, index == 1 ? 9 : 7, 2,
            Map.of(Role.DECK_SURFACE, index == 0 ? "minecraft:oak_planks" : "minecraft:smooth_stone",
                Role.DECK_BODY, "minecraft:stone_bricks"), null, null, null, null, null, null,
            null, null, null, null, null, cover));
    }

    private static Section styledSlab(BridgeCrossSection.Use use, int width, int thickness, String surface, SupportSpec supports) {
        var edge = new BridgeCrossSection.Band(BridgeCrossSection.Kind.EDGE, 1, "minecraft:stone_bricks");
        var passage = new BridgeCrossSection.Band(use == BridgeCrossSection.Use.FOOT
            ? BridgeCrossSection.Kind.WALK : BridgeCrossSection.Kind.TRAVEL, width - 2, surface);
        var cross = new BridgeCrossSection(use, List.of(edge, passage, edge),
            "minecraft:stone_bricks", "minecraft:stone_bricks");
        return new Section(Structure.BEAM_SLAB, 1, width, thickness,
            Map.of(Role.DECK_SURFACE, surface, Role.DECK_BODY, "minecraft:stone_bricks"),
            null, null, supports, null, null, cross);
    }

    private static final Map<Role, String> BEAM_MATERIALS = Map.of(
        Role.DECK_SURFACE, "minecraft:smooth_stone", Role.DECK_BODY, "minecraft:stone_bricks",
        Role.MAIN_GIRDER, "minecraft:gray_concrete");
    public static final Map<String, Section> PRESETS = registry(
        covered(0), covered(1), covered(2), chineseCovered(), glassSkybridge(), glassAtrium(),
        trestle(0, 7, 8, BridgeTrestle.Brace.CROSS), trestle(1, 9, 10, BridgeTrestle.Brace.CROSS),
        trestle(2, 7, 6, BridgeTrestle.Brace.SINGLE), lowBoardwalk(),
        suspension(0, 13, 2, 18, 5, 4, false, "minecraft:smooth_stone", "minecraft:light_gray_concrete", "minecraft:black_concrete", "minecraft:stone_bricks"),
        suspension(1, 11, 2, 14, 4, 6, false, "minecraft:gray_concrete", "minecraft:light_gray_concrete", "minecraft:black_concrete", "minecraft:stone_bricks"),
        suspension(2, 9, 2, 10, 2, 3, true, "minecraft:oak_planks", "minecraft:oak_planks", "minecraft:deepslate_bricks", "minecraft:stone_bricks"),
        suspension(3, 13, 2, 20, 6, 4, false, "minecraft:gray_concrete", "minecraft:red_terracotta", "minecraft:black_concrete", "minecraft:stone_bricks"),
        suspension(4, 9, 2, 10, 3, 3, true, "minecraft:spruce_planks", "minecraft:dark_oak_planks", "minecraft:deepslate_bricks", "minecraft:cobblestone"),
        footSuspensionRailed(),
        stayed(0, BridgeStay.Tower.H, BridgeStay.Pattern.FAN),
        stayed(1, BridgeStay.Tower.A, BridgeStay.Pattern.SEMI),
        stayed(2, BridgeStay.Tower.SINGLE, BridgeStay.Pattern.SEMI),
        stayed(3, BridgeStay.Tower.H, BridgeStay.Pattern.HARP),
        seaStayed(), diamondStayed(), invertedYStayed(), pedestrianStayed(),
        new Preset(WARREN, truss(BridgeTruss.Pattern.WARREN, BridgeTruss.Placement.THROUGH, 6,
            "minecraft:red_terracotta", "minecraft:gray_concrete", "minecraft:deepslate_bricks")),
        new Preset(DECK_WARREN, truss(BridgeTruss.Pattern.WARREN, BridgeTruss.Placement.DECK, 6,
            "minecraft:deepslate_bricks", "minecraft:gray_concrete", "minecraft:stone_bricks")),
        new Preset(PRATT, truss(BridgeTruss.Pattern.PRATT, BridgeTruss.Placement.THROUGH, 6,
            "minecraft:cyan_terracotta", "minecraft:light_gray_concrete", "minecraft:gray_concrete")),
        new Preset(HOWE, truss(BridgeTruss.Pattern.HOWE, BridgeTruss.Placement.THROUGH, 6,
            "minecraft:spruce_planks", "minecraft:oak_planks", "minecraft:dark_oak_planks")),
        new Preset(STEEL_RAIL_TRUSS, truss(BridgeTruss.Pattern.WARREN, BridgeTruss.Placement.THROUGH, 7,
            "minecraft:polished_blackstone_bricks", "minecraft:gray_concrete", "minecraft:deepslate_bricks")),
        new Preset(STRAIGHT_FRAME, frame(BridgeFrame.Kind.STRAIGHT)),
        new Preset(V_FRAME, frame(BridgeFrame.Kind.V)),
        new Preset(PORTAL_FRAME, frame(BridgeFrame.Kind.PORTAL)),
        new Preset(STONE_ARCH, arch(BridgeArch.Shape.CIRCULAR, BridgeArch.Web.SOLID, 9, false)),
        new Preset(OPEN_ARCH, arch(BridgeArch.Shape.PARABOLA, BridgeArch.Web.POSTS, 7, false)),
        new Preset(RIB_ARCH, arch(BridgeArch.Shape.SEMI_ELLIPSE, BridgeArch.Web.POSTS, 2, true)),
        new Preset(THROUGH_ARCH, arch(BridgeArch.Shape.PARABOLA, BridgeArch.Web.HANGERS, 1, true)),
        new Preset(SKY_ARCH, skyArch()),
        new Preset(ROMAN_VIADUCT, romanViaduct()),
        new Preset(GARDEN_ARCH, gardenArch()),
        new Preset(SLAB, new Section(Structure.BEAM_SLAB, 1, 7, 2, Map.of(
            Role.DECK_SURFACE, "minecraft:smooth_stone", Role.DECK_BODY, "minecraft:stone_bricks"))),
        new Preset(BOX, new Section(Structure.BEAM_BOX, 1, 11, 2, BEAM_MATERIALS, new Box(7, 4, true, 1), null)),
        new Preset(TWIN, new Section(Structure.BEAM_TWIN_GIRDER, 1, 11, 2, BEAM_MATERIALS, null, new Twin(6, 1, 3, 4))),
        new Preset(RAIL_BED, styledSlab(BridgeCrossSection.Use.RAIL_BED, 7, 2, "minecraft:andesite",
            new SupportSpec(LayoutMode.AUTO, 16, Pier.SINGLE, 2, 2, 0, 7, 2, 1,
                "minecraft:smooth_stone", "minecraft:stone_bricks", true))),
        new Preset(RAIL_TRACK, railTrackBridge()),
        new Preset(FOOT, styledSlab(BridgeCrossSection.Use.FOOT, 5, 2, "minecraft:oak_planks", null)),
        new Preset(WALL, styledSlab(BridgeCrossSection.Use.ROAD, 9, 2, "minecraft:gray_concrete",
            new SupportSpec(LayoutMode.AUTO, 16, Pier.WALL, 7, 2, 0, 9, 2, 1,
                "minecraft:smooth_stone", "minecraft:stone_bricks", true))),
        new Preset(CASTLE, castleBridge()),
        new Preset(HIGHWAY_VIADUCT, highwayViaduct()),
        new Preset(TWIN_STEPPED, twinSteppedViaduct()),
        new Preset(CASTLE_GATE, castleGateBridge()));

    public enum Diagnostic {
        PATH_REQUIRED(true), MATERIAL_UNVERIFIED(false);

        public final boolean blocking;

        Diagnostic(boolean blocking) {
            this.blocking = blocking;
        }
    }

    /** Null alignment is the only unset-path representation. */
    public record Design(UUID id, long revision, String name, Alignment alignment, double elevation, Section section,
                         BridgeProfile profile, BridgeSpans spans, com.plot.api.world.RoadSectionView source) {
        public Design(UUID id, long revision, String name, Alignment alignment, double elevation, Section section,
                      BridgeProfile profile, BridgeSpans spans) {
            this(id, revision, name, alignment, elevation, section, profile, spans, null);
        }
        public Design(UUID id, long revision, String name, Alignment alignment, double elevation, Section section,
                      BridgeProfile profile) {
            this(id, revision, name, alignment, elevation, section, profile, null);
        }

        public Design(UUID id, long revision, String name, Alignment alignment, double elevation, Section section) {
            this(id, revision, name, alignment, elevation, section, null);
        }

        public Design edit(String title, Alignment path, double y, Section parameters, BridgeProfile nextProfile) {
            return edit(title, path, y, parameters, nextProfile, spans);
        }

        public Design edit(String title, Alignment path, double y, Section parameters,
                           BridgeProfile nextProfile, BridgeSpans nextSpans) {
            return new Design(id, Math.incrementExact(revision), title, path, y, parameters, nextProfile, nextSpans, source);
        }

        public Design {
            if (name != null && name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > NAME_BYTES) {
                throw new IllegalArgumentException("name");
            }
            Objects.requireNonNull(id);
            Objects.requireNonNull(section);
            if (alignment != null && section.support() != null && (section.spans(alignment) > 1 || spans != null && spans.marks().size() > 2)) {
                checkState(section.support().pierMaterial());
                checkState(section.support().capMaterial());
            }
            if (section.abutment() != null && section.abutment().enabled())
                checkState(section.abutment().material());
            if (alignment != null && Math.ceil(alignment.length()) * Math.ceil(section.width())
                    * (Math.ceil(section.thickness()) + section.girderHeight()) > MAX_VOLUME) throw new IllegalArgumentException("budget");
            if (revision < 1) throw new IllegalArgumentException("revision");
            if (name == null || name.isBlank() || name.indexOf('\0') >= 0) throw new IllegalArgumentException("name");
            if (!Double.isFinite(elevation)) throw new IllegalArgumentException("elevation");
        }

        public static Design draft(String name) {
            return new Design(UUID.randomUUID(), 1, name, null, 64, PRESETS.get(SLAB));
        }

        int endWalkY() {
            return profile == null ? (int) Math.floor(elevation) : profile.endY();
        }

        public Design copy(String newName) {
            return new Design(UUID.randomUUID(), 1, newName, alignment, elevation, section, profile, spans, source);
        }

        public Design edit(String title, Alignment path, double y, Section parameters) {
            return edit(title, path, y, parameters, profile);
        }

        public Design applyPreset(String preset) {
            Section next = PRESETS.get(preset);
            if (next == null) throw new IllegalArgumentException("preset");
            return edit(name, alignment, elevation, next);
        }

        public Design applySlab() {
            return applyPreset(SLAB);
        }

        public List<Diagnostic> validate() {
            return alignment == null
                ? List.of(Diagnostic.PATH_REQUIRED, Diagnostic.MATERIAL_UNVERIFIED)
                : List.of(Diagnostic.MATERIAL_UNVERIFIED);
        }
    }
}
