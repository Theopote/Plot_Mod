package com.plot.plugin.road.lamp;

import com.plot.core.block.BlockSpec;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The preset library, designer and road placement all consume this compiler's voxels. */
public final class RoadLampCompiler {
    private static final int MAX_CACHED_STYLES = 64;
    private static final Map<RoadLampStyle, List<Voxel>> CACHE = new LinkedHashMap<>(16, 0.75f, true);

    private RoadLampCompiler() {
    }

    /**
     * @param levelIndex 所属灯具层（0-based）；杆身/底座等非层体素为 -1
     * @param fixture    true 当且仅当该体素是 emitHead 写入的真实灯头（非发光灯臂）
     */
    public record Voxel(BlockPos position, String block, int levelIndex, boolean fixture) {
        public Voxel(BlockPos position, String block, int levelIndex) {
            this(position, block, levelIndex, false);
        }

        public Voxel(BlockPos position, String block) {
            this(position, block, -1, false);
        }
    }

    public static synchronized List<Voxel> compile(RoadLampStyle style) {
        var voxels = CACHE.computeIfAbsent(style, RoadLampCompiler::compileStructure);
        if (CACHE.size() > MAX_CACHED_STYLES) {
            CACHE.remove(CACHE.keySet().iterator().next());
        }
        return voxels;
    }

    /** Designer layout head count — must match {@link #compiledHeadCount(List)} for legal styles. */
    public static int expectedHeadCount(RoadLampStyle style) {
        return style.levels().stream().mapToInt(level -> switch (level.layout()) {
            case SINGLE, INWARD, OUTWARD -> 1;
            case TWIN -> 2;
            case TRIPLE -> 3;
            case CROSS -> 4;
        }).sum();
    }

    /** LFC05: count voxels marked as real fixtures during emitHead. */
    public static int compiledHeadCount(List<Voxel> voxels) {
        int count = 0;
        for (Voxel voxel : voxels) {
            if (voxel.fixture()) {
                count++;
            }
        }
        return count;
    }

    private static List<Voxel> compileStructure(RoadLampStyle style) {
        Map<BlockPos, String> blocks = new LinkedHashMap<>();
        Map<BlockPos, Integer> levelOf = new HashMap<>();
        Set<BlockPos> fixtures = new HashSet<>();
        var material = style.resolvedMaterials();
        for (int y = 0; y < style.height(); y++) {
            blocks.put(new BlockPos(0, y, 0), material.pole());
        }
        if (style.plinth()) {
            blocks.put(BlockPos.ORIGIN, material.trim());
            if (style.detail() == RoadLampStyle.Detail.HERITAGE) {
                blocks.put(BlockPos.ORIGIN.up(), material.beam());
            }
        }
        List<RoadLampStyle.Level> levels = style.levels();
        for (int levelIndex = 0; levelIndex < levels.size(); levelIndex++) {
            var level = levels.get(levelIndex);
            int y = level.y();
            blocks.put(new BlockPos(0, y, 0), material.trim());
            if (style.detail() == RoadLampStyle.Detail.HERITAGE) {
                blocks.replace(new BlockPos(0, y - 1, 0), material.pole(), material.beam());
            }
            if (style.detail() == RoadLampStyle.Detail.EAVES && level.mount() == RoadLampStyle.Mount.HOOD) {
                blocks.putIfAbsent(new BlockPos(0, y + 1, 0), material.beam());
            }
            switch (level.layout()) {
                case SINGLE -> emitHead(blocks, levelOf, fixtures, level, material, style.detail(), 0, 0, levelIndex);
                case INWARD -> emitHead(blocks, levelOf, fixtures, level, material, style.detail(), 1, 0, levelIndex);
                case OUTWARD -> emitHead(blocks, levelOf, fixtures, level, material, style.detail(), -1, 0, levelIndex);
                case TWIN, TRIPLE, CROSS -> {
                    emitHead(blocks, levelOf, fixtures, level, material, style.detail(), 1, 0, levelIndex);
                    emitHead(blocks, levelOf, fixtures, level, material, style.detail(), -1, 0, levelIndex);
                    if (level.layout() == RoadLampStyle.Layout.TRIPLE) {
                        emitHead(blocks, levelOf, fixtures, level, material, style.detail(), 0, 0, levelIndex);
                    }
                    if (level.layout() == RoadLampStyle.Layout.CROSS) {
                        emitHead(blocks, levelOf, fixtures, level, material, style.detail(), 0, 1, levelIndex);
                        emitHead(blocks, levelOf, fixtures, level, material, style.detail(), 0, -1, levelIndex);
                    }
                }
            }
        }
        List<Voxel> voxels = blocks.entrySet().stream()
            .map(entry -> new Voxel(
                entry.getKey(),
                entry.getValue(),
                levelOf.getOrDefault(entry.getKey(), -1),
                fixtures.contains(entry.getKey())))
            .toList();
        // LFC05: production compile verifies fixture count against layout semantics.
        int expected = expectedHeadCount(style);
        int actual = compiledHeadCount(voxels);
        if (expected != actual) {
            throw new IllegalStateException(
                "lamp fixture count mismatch for '" + style.name() + "': expected "
                    + expected + " got " + actual);
        }
        return voxels;
    }

    private static void emitHead(Map<BlockPos, String> blocks, Map<BlockPos, Integer> levelOf,
                                 Set<BlockPos> fixtures, RoadLampStyle.Level level,
                                 RoadLampStyle.MaterialParts material,
                                 RoadLampStyle.Detail detail, int dx, int dz, int levelIndex) {
        int reach = dx == 0 && dz == 0 ? 0 : level.reach();
        int y = level.y();
        for (int i = 1; i <= reach; i++) {
            String beam = detail == RoadLampStyle.Detail.URBAN && i < reach
                ? material.slabTop() : material.beam();
            putLevel(blocks, levelOf, fixtures, new BlockPos(i * dx, y, i * dz), beam, levelIndex);
            if (detail == RoadLampStyle.Detail.EAVES && level.mount() == RoadLampStyle.Mount.HOOD) {
                var ridge = new BlockPos(i * dx, y + 1, i * dz);
                putLevel(blocks, levelOf, fixtures, ridge, material.beam(), levelIndex);
                putLevelIfAbsent(blocks, levelOf, fixtures, ridge.add(-dz, 0, dx), material.slabBottom(), levelIndex);
                putLevelIfAbsent(blocks, levelOf, fixtures, ridge.add(dz, 0, -dx), material.slabBottom(), levelIndex);
            }
        }
        BlockPos tip = new BlockPos(reach * dx, y, reach * dz);
        switch (level.mount()) {
            case TOP -> putFixture(blocks, levelOf, fixtures, tip.up(), level.light().block(false), levelIndex);
            case CHAIN -> {
                for (int i = 1; i <= level.chain(); i++) {
                    putLevel(blocks, levelOf, fixtures, tip.down(i), "minecraft:iron_chain[axis=y]", levelIndex);
                }
                putFixture(blocks, levelOf, fixtures, tip.down(level.chain() + 1),
                    level.light().block(true), levelIndex);
                if (detail == RoadLampStyle.Detail.TIMBER) {
                    putLevelIfAbsent(blocks, levelOf, fixtures, tip.add(dx, 0, dz), material.slabTop(), levelIndex);
                    if (reach > 1) {
                        putLevelIfAbsent(blocks, levelOf, fixtures,
                            new BlockPos(dx, y - 1, dz), material.trim(), levelIndex);
                    }
                }
            }
            case HOOD -> {
                putFixture(blocks, levelOf, fixtures, tip.down(), level.light().block(true), levelIndex);
                putLevel(blocks, levelOf, fixtures, tip.up(), material.trim(), levelIndex);
                putLevel(blocks, levelOf, fixtures, tip.add(-dz, 0, dx), material.trim(), levelIndex);
                putLevel(blocks, levelOf, fixtures, tip.add(dz, 0, -dx), material.trim(), levelIndex);
            }
        }
    }

    private static void putFixture(Map<BlockPos, String> blocks, Map<BlockPos, Integer> levelOf,
                                   Set<BlockPos> fixtures, BlockPos pos, String block, int levelIndex) {
        blocks.put(pos, block);
        levelOf.put(pos, levelIndex);
        fixtures.add(pos);
    }

    private static void putLevel(Map<BlockPos, String> blocks, Map<BlockPos, Integer> levelOf,
                                 Set<BlockPos> fixtures, BlockPos pos, String block, int levelIndex) {
        blocks.put(pos, block);
        levelOf.put(pos, levelIndex);
        // LFD06: non-fixture writes clear stale fixture marks at the same cell.
        fixtures.remove(pos);
    }

    private static void putLevelIfAbsent(Map<BlockPos, String> blocks, Map<BlockPos, Integer> levelOf,
                                         Set<BlockPos> fixtures, BlockPos pos, String block, int levelIndex) {
        if (blocks.putIfAbsent(pos, block) == null) {
            levelOf.putIfAbsent(pos, levelIndex);
            fixtures.remove(pos);
        }
    }

    public static List<Voxel> position(List<Voxel> local, BlockPos anchor, int inwardX, int inwardZ) {
        return local.stream().map(voxel -> {
            BlockPos p = voxel.position();
            return new Voxel(
                anchor.add(
                    p.getX() * inwardX - p.getZ() * inwardZ,
                    p.getY(),
                    p.getX() * inwardZ + p.getZ() * inwardX),
                rotateBlockState(voxel.block(), inwardX, inwardZ),
                voxel.levelIndex(),
                voxel.fixture());
        }).toList();
    }

    /** 随道路内向法线旋转方块状态中的水平朝向（facing）与水平轴（axis=x/z）。 */
    static String rotateBlockState(String block, int inwardX, int inwardZ) {
        if (block == null || (inwardX == 1 && inwardZ == 0) || !block.contains("[")) {
            return block;
        }
        BlockSpec spec = BlockSpec.parse(block);
        if (spec.properties().isEmpty()) {
            return block;
        }
        Map<String, String> rotated = new LinkedHashMap<>();
        boolean changed = false;
        for (var entry : spec.properties().entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if ("facing".equals(key)) {
                String next = rotateFacing(value, inwardX, inwardZ);
                if (!next.equals(value)) {
                    changed = true;
                }
                rotated.put(key, next);
            } else if ("axis".equals(key) && inwardX == 0 && inwardZ != 0) {
                String next = "x".equals(value) ? "z" : ("z".equals(value) ? "x" : value);
                if (!next.equals(value)) {
                    changed = true;
                }
                rotated.put(key, next);
            } else {
                rotated.put(key, value);
            }
        }
        if (!changed) {
            return block;
        }
        StringBuilder sb = new StringBuilder(spec.blockId()).append('[');
        boolean first = true;
        for (var entry : rotated.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.append(']').toString();
    }

    private static String rotateFacing(String facing, int inwardX, int inwardZ) {
        int fx;
        int fz;
        switch (facing) {
            case "east" -> { fx = 1; fz = 0; }
            case "west" -> { fx = -1; fz = 0; }
            case "south" -> { fx = 0; fz = 1; }
            case "north" -> { fx = 0; fz = -1; }
            default -> { return facing; }
        }
        int rx = fx * inwardX - fz * inwardZ;
        int rz = fx * inwardZ + fz * inwardX;
        if (rx > 0) return "east";
        if (rx < 0) return "west";
        if (rz > 0) return "south";
        if (rz < 0) return "north";
        return facing;
    }
}
