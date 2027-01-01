package com.plot.plugin.bridge;

import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.core.block.BlockSpec;
import com.plot.core.context.PluginContext;
import com.plot.plugin.bridge.BridgePlacementPlan.Key;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.bridge.BridgeRoadCandidates.Occupancy;
import com.plot.plugin.bridge.BridgeSupports.Cell;
import com.plot.plugin.bridge.BridgeSupports.Kind;
import com.plot.plugin.bridge.BridgeSupports.Sample;
import net.minecraft.block.*;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Client-thread world adapter. No registry/world lookups at plugin discovery time. */
final class BridgeSite implements BridgeSupports.Land {
    private final PluginContext context;

    BridgeSite(PluginContext context) { this.context = context; }

    World world() {
        World w = context.clientWorld().currentWorld();
        if (w == null) throw new IllegalArgumentException("world");
        return w;
    }

    WorldProjectionSnapshot projection() {
        var snapshot = context.coordinates().captureProjection();
        if (snapshot == null || !snapshot.isValid()) throw new IllegalArgumentException("projection");
        return snapshot;
    }

    void ready() {
        if (!context.hasWorldServices() || !context.placement().supportsCheckedWrites()
                || !context.projection().checkWorldModificationReadiness().ready())
            throw new IllegalArgumentException("permission");
        if (context.placement().isBusy() || context.commands().isInTransaction())
            throw new IllegalArgumentException("busy");
    }

    Key key(BridgeSession session, Design d) {
        return key(session, d, false);
    }

    Key key(BridgeSession session, Design d, boolean freeBuild) {
        World w = world();
        String dim = w.getRegistryKey().getValue().toString();
        String connection = context.clientWorld().worldSessionKey();
        if (connection == null || connection.isBlank()) throw new IllegalArgumentException("world");
        return new Key(session.identity().toString(), d.id(), d.revision(), connection, dim,
            connection + "/" + System.identityHashCode(w), projection().toString(),
            "fixed-y/" + w.getBottomY() + "/" + w.getHeight(), BridgePlanner.materials(d, this).toString(),
            BridgePlanner.algorithm(d.section()) + (d.spans() == null ? "" : "/spans-v1/" + d.spans())
                + (d.profile() == null ? "" : "/profile-v1/" + d.profile())
                + (d.alignment() != null && d.alignment().shape() != null
                ? "/curve-v2/" + d.alignment() : "") + (BridgeSupports.active(d)
                ? (BridgeSupports.allowWater(d) ? "/water-1" : "/land-1.2b2") : ""),
            freeBuild ? "free-build-v1" : "checked-full-cubes-v1");
    }

    boolean sameWorld(Key key) {
        World w = context.clientWorld().currentWorld();
        return w != null && key.world().equals(context.clientWorld().worldSessionKey())
            && key.dimension().equals(w.getRegistryKey().getValue().toString())
            && key.session().equals(key.world() + "/" + System.identityHashCode(w));
    }

    Occupancy clearanceOccupancy(com.plot.api.world.RoadSectionView.Position cell) {
        try {
            checkReachable(cell.x(), cell.z(), cell.y());
            return readClearance(world(), new BlockPos(cell.x(), cell.y(), cell.z()));
        } catch (RuntimeException unavailable) {
            return Occupancy.UNKNOWN;
        }
    }

    static Occupancy readClearance(World w, BlockPos p) {
        if (p.getY() < w.getBottomY() || p.getY() >= w.getBottomY() + w.getHeight()
                || !w.getWorldBorder().contains(p) || !w.isChunkLoaded(p.getX() >> 4, p.getZ() >> 4))
            return Occupancy.UNKNOWN;
        var state = w.getBlockState(p);
        return state.isAir() && !state.hasBlockEntity() && state.getFluidState().isEmpty()
            && w.getBlockEntity(p) == null ? Occupancy.AIR : Occupancy.OCCUPIED;
    }

    /** World bounds, chunk load, and placement reachability — never skips for water overlays. */
    @Override public void checkReachable(int x, int z, int y) {
        World w = world();
        BlockPos p = new BlockPos(x, y, z);
        if (y < w.getBottomY() || y >= w.getBottomY() + w.getHeight()
                || !w.getWorldBorder().contains(p)) throw new IllegalArgumentException("bounds");
        if (!w.isChunkLoaded(x >> 4, z >> 4)) throw new IllegalArgumentException("chunk");
        if (!context.projection().canPlaceAt(p)) throw new IllegalArgumentException("chunk");
    }

    @Override
    public void checkColumn(int x, int z, int bottom, int top) {
        World w = world();
        BlockPos p = new BlockPos(x, bottom, z);
        if (bottom < w.getBottomY() || top > w.getBottomY() + w.getHeight()
                || !w.getWorldBorder().contains(p)) throw new IllegalArgumentException("bounds");
        if (!w.isChunkLoaded(x >> 4, z >> 4))
            throw new IllegalArgumentException("chunk");
        for (int y = bottom; y < top; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            if (!context.projection().canPlaceAt(pos))
                throw new BridgeSupports.Problem("chunk", new Cell(x, z), y, null);
            BlockState state = w.getBlockState(pos);
            if (!restorable(state, w, pos))
                throw new BridgeSupports.Problem("protected", new Cell(x, z), y, describe(state));
        }
    }

    @Override public Sample probe(Cell c, int y) { return sample(world(), c, y, false); }

    @Override public Sample probeExcavation(Cell c, int y) { return sample(world(), c, y, true); }

    static Sample sample(World w, Cell c, int y, boolean excavation) {
        BlockPos p = new BlockPos(c.x(), y, c.z());
        if (!w.isChunkLoaded(c.x() >> 4, c.z() >> 4))
            throw new BridgeSupports.Problem("chunk", c);
        if (y < w.getBottomY()) throw new BridgeSupports.Problem("no_ground", c);
        if (y >= w.getBottomY() + w.getHeight() || !w.getWorldBorder().contains(p))
            throw new BridgeSupports.Problem("bounds", c);
        return excavation ? sampleExcavation(w, p) : classify(w.getBlockState(p), w, p);
    }

    /** Loaded-chunk WORLD_SURFACE top; never autoloads. Failures throw — no silent fallback. */
    @Override public int columnTopY(Cell c, int fallback) {
        return columnTopY(world(), c);
    }

    static int columnTopY(World w, Cell c) {
        if (!w.getWorldBorder().contains(new BlockPos(c.x(), w.getBottomY(), c.z())))
            throw new BridgeSupports.Problem("bounds", c);
        if (!w.isChunkLoaded(c.x() >> 4, c.z() >> 4))
            throw new BridgeSupports.Problem("chunk", c);
        int top = w.getTopY(net.minecraft.world.Heightmap.Type.WORLD_SURFACE, c.x(), c.z());
        return surfaceY(c, top, w.getBottomY(), w.getHeight());
    }

    /**
     * Samples solid ground walk Y (OCEAN_FLOOR when submerged) and water surface walk Y
     * (Integer.MIN_VALUE on dry land) for profile elevation display.
     */
    int[] columnTerrainAndWaterY(Cell c) {
        World w = world();
        if (!w.getWorldBorder().contains(new BlockPos(c.x(), w.getBottomY(), c.z())))
            throw new BridgeSupports.Problem("bounds", c);
        if (!w.isChunkLoaded(c.x() >> 4, c.z() >> 4))
            throw new BridgeSupports.Problem("chunk", c);
        int surfaceTop = w.getTopY(net.minecraft.world.Heightmap.Type.WORLD_SURFACE, c.x(), c.z());
        int surfaceY = surfaceY(c, surfaceTop, w.getBottomY(), w.getHeight());
        int floorTop = w.getTopY(net.minecraft.world.Heightmap.Type.OCEAN_FLOOR, c.x(), c.z());
        int floorY = floorTop > w.getBottomY() && floorTop <= w.getBottomY() + w.getHeight()
            ? floorTop - 1 : surfaceY;
        boolean hasWater = surfaceY > floorY
            && !w.getBlockState(new BlockPos(c.x(), surfaceY, c.z())).getFluidState().isEmpty();
        int groundWalk = (hasWater ? floorY : surfaceY) + 1;
        int waterWalk = hasWater ? surfaceY + 1 : Integer.MIN_VALUE;
        return new int[]{groundWalk, waterWalk};
    }

    static int surfaceY(Cell c, int top, int bottom, int height) {
        if (top <= bottom) throw new BridgeSupports.Problem("no_ground", c);
        if (top > bottom + height) throw new BridgeSupports.Problem("bounds", c);
        return top - 1;
    }

    BridgeApproachAnalysis.WorldBounds worldBounds() {
        World w = world();
        return new BridgeApproachAnalysis.WorldBounds(w.getBottomY(), w.getHeight());
    }

    /**
     * Stable world identity: session + dimension + world instance + projection.
     * Throws on incomplete identity — do not invent a success stamp.
     */
    String approachWorldIdentity() {
        World w = world();
        String dim = w.getRegistryKey().getValue().toString();
        String connection = context.clientWorld().worldSessionKey();
        if (connection == null || connection.isBlank()) throw new IllegalArgumentException("world");
        return connection + "|" + dim + "|" + System.identityHashCode(w) + "|" + projection().toString();
    }

    static boolean replaceableFoliage(BlockState state) {
        if (state == null || state.isAir() || state.hasBlockEntity() || !state.getFluidState().isEmpty())
            return false;
        Block block = state.getBlock();
        return state.isReplaceable()
            || block instanceof LeavesBlock
            || block instanceof PlantBlock
            || block instanceof VineBlock
            || block instanceof SugarCaneBlock
            || block instanceof BambooBlock
            || block instanceof BambooShootBlock
            || block instanceof CactusBlock
            || block instanceof AbstractPlantPartBlock
            || block instanceof MultifaceBlock
            || block instanceof CarpetBlock
            || block instanceof LilyPadBlock
            || block instanceof SnowBlock;
    }

    private static boolean aquaticPlant(BlockState state) {
        Block block = state.getBlock();
        return block instanceof SeagrassBlock
            || block instanceof TallSeagrassBlock
            || block instanceof KelpBlock
            || block instanceof KelpPlantBlock;
    }

    /**
     * Shared terrain classification for production probe and ServerWorld GameTests.
     * Caller is responsible for chunk/bounds checks.
     */
    static Sample classify(BlockState state, World w, BlockPos pos) {
        if (state.isOf(Blocks.VOID_AIR)) return Sample.of(Kind.UNAVAILABLE, describe(state));
        if (state.isOf(Blocks.AIR) || state.isOf(Blocks.CAVE_AIR) || replaceableFoliage(state))
            return Sample.air();
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            if (aquaticPlant(state)) return Sample.of(Kind.WATER_SOURCE, describe(state));
            if (!(state.getBlock() instanceof FluidBlock)
                    || fluid.getFluid() == net.minecraft.fluid.Fluids.LAVA
                    || fluid.getFluid() == net.minecraft.fluid.Fluids.FLOWING_LAVA)
                return Sample.of(Kind.PROTECTED, describe(state));
            if (fluid.isStill() && fluid.getFluid() == net.minecraft.fluid.Fluids.WATER)
                return Sample.of(Kind.WATER_SOURCE, describe(state));
            return Sample.of(Kind.FLOWING_WATER, describe(state));
        }
        boolean fullCube = state.isFullCube(w, pos) && Block.isShapeFullCube(state.getCollisionShape(w, pos));
        // Non-full-cube detail (fence/wall/slab/lantern/…) is an obstacle for clearance and pier
        // shafts — PROTECTED, not AIR. Free-build already skips blocked stations instead of
        // pretending decorations are empty air (H485 / A503 fence refuse).
        boolean naturalBed = naturalBed(state);
        boolean validSupport = com.plot.core.terrain.EngineeringTerrainService.isEngineeringTerrain(state)
            || stable(state, w, pos)
            || detailMaterial(state, w, pos)
            || naturalBed;
        if (!validSupport
                || state.hasBlockEntity()
                || (!naturalBed && state.getBlock() instanceof FallingBlock)
                || !fullCube)
            return Sample.of(Kind.PROTECTED, describe(state));
        return Sample.of(Kind.SUPPORT_GROUND, describe(state));
    }

    static boolean stable(BlockState state, World w, BlockPos pos) {
        Block block = state.getBlock();
        if (state.isAir() || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                || block instanceof FallingBlock || state.getHardness(w, pos) < 0) return false;
        if (block.getClass() != Block.class && block.getClass() != PillarBlock.class) return false;
        // Palette checks use BlockPos.ORIGIN as a sentinel — canPlaceAt there is meaningless
        // (unloaded/bedrock) and falsely rejects valid solids such as polished_deepslate.
        boolean placeOk = BlockPos.ORIGIN.equals(pos) || state.canPlaceAt(w, pos);
        return state.isFullCube(w, pos) && Block.isShapeFullCube(state.getCollisionShape(w, pos))
            && placeOk && !state.hasRandomTicks();
    }

    /**
     * Deck / cross-band surface gate. Keeps {@link #stable} for load-bearing roles, but allows
     * natural ballast (sand/gravel) used by {@link BridgeCrossSection.Use#RAIL_TRACK} presets.
     */
    static boolean deckSurfaceMaterial(BlockState state, World w, BlockPos pos) {
        if (stable(state, w, pos)) return true;
        if (!naturalBed(state) || state.hasBlockEntity() || !state.getFluidState().isEmpty()) return false;
        boolean palette = BlockPos.ORIGIN.equals(pos);
        if (!palette && state.getHardness(w, pos) < 0) return false;
        boolean placeOk = palette || state.canPlaceAt(w, pos);
        return state.isFullCube(w, pos) && Block.isShapeFullCube(state.getCollisionShape(w, pos)) && placeOk;
    }

    private static boolean naturalBed(BlockState state) {
        return state.isOf(Blocks.SAND) || state.isOf(Blocks.RED_SAND) || state.isOf(Blocks.GRAVEL);
    }

    /**
     * Architectural detail allow-list for non-load-bearing roles (railings, lights, stays, cables,
     * hangers, cover posts/roofs). Keeps {@link #stable} strict for structural blocks and terrain.
     */
    static boolean detailMaterial(BlockState state, World w, BlockPos pos) {
        if (stable(state, w, pos)) return true;
        Block block = state.getBlock();
        // Palette checks use ORIGIN; world hardness there is unreliable (unloaded/bedrock).
        boolean palette = BlockPos.ORIGIN.equals(pos);
        if (state.isAir() || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                || block instanceof FallingBlock
                || (!palette && state.getHardness(w, pos) < 0)
                || state.hasRandomTicks()) return false;
        return block instanceof WallBlock
            || block instanceof FenceBlock
            || block instanceof FenceGateBlock
            || block instanceof PaneBlock
            || block instanceof ChainBlock
            || block instanceof LanternBlock
            || block instanceof SlabBlock
            || block instanceof StairsBlock
            || block instanceof TrapdoorBlock
            || block instanceof TransparentBlock
            || block instanceof OxidizableBlock
            || state.getLuminance() > 0;
    }

    private static boolean restorable(BlockState state, World w, BlockPos pos) {
        if (state.isOf(Blocks.AIR) || state.isOf(Blocks.CAVE_AIR)
                || replaceableFoliage(state) || stable(state, w, pos)
                || detailMaterial(state, w, pos)) {
            return true;
        }
        if (state.hasBlockEntity() || state.getHardness(w, pos) < 0) return false;
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            return aquaticPlant(state)
                || (state.getBlock() instanceof FluidBlock
                    && (fluid.getFluid() == net.minecraft.fluid.Fluids.WATER
                        || fluid.getFluid() == net.minecraft.fluid.Fluids.FLOWING_WATER));
        }
        Block block = state.getBlock();
        return com.plot.core.terrain.EngineeringTerrainService.isEngineeringTerrain(state)
            || block instanceof SpreadableBlock
            || block instanceof DirtPathBlock
            || block instanceof FarmlandBlock
            || state.isOf(Blocks.SAND)
            || state.isOf(Blocks.RED_SAND)
            || state.isOf(Blocks.GRAVEL)
            || state.isOf(Blocks.SNOW_BLOCK);
    }

    /**
     * Shared production excavation admission — client + ServerWorld GameTests.
     * Requires natural engineering terrain AND existing {@link #stable}/{@link #restorable}
     * (does not widen global restorable).
     */
    static boolean excavationClearable(BlockState state, World w, BlockPos pos) {
        if (state == null || w == null || pos == null) return false;
        Sample sample = classify(state, w, pos);
        if (sample.kind() != Kind.SUPPORT_GROUND) return false;
        if (!state.getFluidState().isEmpty()) return false;
        if (state.hasBlockEntity() || state.getBlock() instanceof FallingBlock) return false;
        if (state.getHardness(w, pos) < 0) return false;
        return approvedSoil(state) && restorable(state, w, pos) && stable(state, w, pos);
    }

    private static boolean approvedSoil(BlockState state) {
        return state.isOf(Blocks.STONE) || state.isOf(Blocks.DIRT) || state.isOf(Blocks.SANDSTONE)
            || state.isOf(Blocks.GRANITE) || state.isOf(Blocks.ANDESITE) || state.isOf(Blocks.DIORITE);
    }

    /**
     * Shared neighbor hazard for excavation. Null if safe; reason code otherwise.
     */
    static String excavationNeighborHazard(BlockState state, World w, BlockPos pos) {
        if (state == null || w == null || pos == null) return "chunk";
        if (!state.getFluidState().isEmpty()) return "excavation_fluid";
        if (state.getBlock() instanceof FallingBlock) return "excavation_gravity";
        if (state.isOf(Blocks.AIR)) return null;
        if (state.hasBlockEntity() || !stable(state, w, pos)) return "excavation_protected";
        if (!approvedSoil(state) && !state.isOf(Blocks.STONE_BRICKS)
            && !state.isOf(Blocks.SMOOTH_STONE) && !state.isOf(Blocks.COBBLESTONE))
            return "excavation_protected";
        return null;
    }

    /** Classify and assess exactly the same state, including on the dedicated server. */
    static Sample sampleExcavation(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        Sample sample = classify(state, world, pos);
        return new Sample(sample.kind(), sample.state(), new BridgeSupports.ExcavationAdmission(
            excavationClearable(state, world, pos), excavationNeighborHazard(state, world, pos)));
    }
    /** Current world state for history / continuity. Null only when the cell is unreachable. */
    String observe(BlockPos pos) {
        World w = world();
        if (!w.getWorldBorder().contains(pos) || !w.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                || pos.getY() < w.getBottomY() || pos.getY() >= w.getBottomY() + w.getHeight())
            return null;
        return describe(w.getBlockState(pos));
    }

    /**
     * First-build overlay: planned still-water cells may be replaced.
     * Does not by itself authorize skipping reachability checks.
     */
    boolean authorizeOverlay(BlockPos pos, BridgeSupports.Snapshot snapshot) {
        if (snapshot == null) return false;
        String water = snapshot.waterAt(pos.getX(), pos.getY(), pos.getZ());
        if (water == null) return false;
        Sample s = probe(new Cell(pos.getX(), pos.getZ()), pos.getY());
        return s.kind() == Kind.WATER_SOURCE || s.kind() == Kind.FLOWING_WATER;
    }

    boolean matchesExpected(BlockPos pos, String expected) {
        String current = observe(pos);
        return current != null && current.equals(expected);
    }

    boolean matchesDetailExpected(BlockPos pos, String expected) {
        return detailStateMatches(observe(pos), expected);
    }

    /**
     * Compares an observed world block state against a planned detail block state.
     * Auto-connecting architectural blocks (walls, fences, panes, stairs) have Minecraft-managed
     * connection/shape properties mutated by neighbor updates after placement; those properties
     * are ignored while block identity and explicit properties (e.g. facing, half, waterlogged)
     * must still match exactly.
     */
    static boolean detailStateMatches(String observed, String expected) {
        if (observed == null || expected == null) return false;
        if (observed.equals(expected)) return true;
        BlockSpec obs = BlockSpec.parse(observed);
        BlockSpec exp = BlockSpec.parse(expected);
        if (!obs.blockId().equals(exp.blockId())) return false;
        var obsProps = new TreeMap<>(obs.properties());
        var expProps = new TreeMap<>(exp.properties());
        for (String autoProp : List.of("north", "south", "east", "west", "up", "shape", "in_wall")) {
            obsProps.remove(autoProp);
            expProps.remove(autoProp);
        }
        return obsProps.equals(expProps);
    }

    String baseline(BlockPos pos) {
        World w = world();
        if (!context.projection().canPlaceAt(pos) || !w.getWorldBorder().contains(pos)
                || !w.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) return null;
        BlockState state = w.getBlockState(pos);
        return restorable(state, w, pos) ? describe(state) : null;
    }

    /**
     * History / construction baseline. Planned water cells use {@link #observe} so built pier
     * shafts remain readable after overlay; dry cells keep the restorable allow-list.
     */
    String baseline(BlockPos pos, BridgeSupports.Snapshot snapshot) {
        if (snapshot != null && snapshot.waterAt(pos.getX(), pos.getY(), pos.getZ()) != null) {
            if (!context.projection().canPlaceAt(pos)) return null;
            return observe(pos);
        }
        return baseline(pos);
    }

    boolean observed(BlockPos pos, String value) {
        return matchesExpected(pos, value);
    }

    private static <T extends Comparable<T>> String property(BlockState state, Property<T> p) {
        return p.name(state.get(p));
    }

    static String describe(BlockState state) {
        Map<String, String> values = new TreeMap<>();
        for (Property<?> p : state.getProperties()) values.put(p.getName(), property(state, p));
        return BlockSpec.with(Registries.BLOCK.getId(state.getBlock()).toString(), values).toSetBlockArgument();
    }

    private static <T extends Comparable<T>> BlockState with(BlockState state, Property<T> p, String raw) {
        return state.with(p, p.parse(raw).orElseThrow(() -> new IllegalArgumentException("material")));
    }

    static BlockState parse(String input) {
        String canonical = BridgeProject.canonicalState(input);
        BlockSpec spec = BlockSpec.parse(canonical);
        Identifier id = Identifier.tryParse(spec.blockId());
        if (id == null || !Registries.BLOCK.containsId(id)) throw new IllegalArgumentException("material");
        Block block = Registries.BLOCK.get(id);
        BlockState state = block.getDefaultState();
        for (var entry : spec.properties().entrySet()) {
            Property<?> p = block.getStateManager().getProperty(entry.getKey());
            if (p == null) throw new IllegalArgumentException("material");
            state = with(state, p, entry.getValue());
        }
        return state;
    }

    @Override
    public String verifyMaterial(String input) {
        return verifyMaterial(input, world());
    }

    static String verifyMaterial(String input, World world) {
        BlockState state = parse(input);
        if (!stable(state, world, BlockPos.ORIGIN)) throw new IllegalArgumentException("material");
        return describe(state);
    }

    @Override
    public String verifyDeckMaterial(String input) {
        return verifyDeckMaterial(input, world());
    }

    static String verifyDeckMaterial(String input, World world) {
        BlockState state = parse(input);
        if (!deckSurfaceMaterial(state, world, BlockPos.ORIGIN)) throw new IllegalArgumentException("material");
        return describe(state);
    }

    @Override
    public String verifyDetailMaterial(String input) {
        return verifyDetailMaterial(input, world());
    }

    static String verifyDetailMaterial(String input, World world) {
        BlockState state = parse(input);
        if (!detailMaterial(state, world, BlockPos.ORIGIN)) throw new IllegalArgumentException("material");
        return describe(state);
    }
}
