package com.plot.plugin.bridge;

import com.plot.api.world.GhostBlockOwners;
import com.plot.api.world.IBlockPlacementService.BlockWrite;
import com.plot.core.command.Command;
import com.plot.infrastructure.event.block.BlockPlacementScheduler;
import com.plot.infrastructure.event.block.GhostBlockManager;
import com.plot.plugin.bridge.BridgePlacementPlan.Key;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import static com.plot.plugin.bridge.SlabChecks.*;

final class PipelineChecks {
    private static final String OWNER = GhostBlockOwners.BRIDGE;
    private final GhostBlockManager ghosts = GhostBlockManager.createIsolatedForTest();
    private final BridgePreview preview = new BridgePreview(ghosts);
    private final BridgeProject.Design d;
    private final Key key;
    private final BridgePlacementPlan plan;

    PipelineChecks() {
        this(design(-5, 1, 22, 15, 3, 2), new Site());
    }

    PipelineChecks(BridgeProject.Design design, SlabPlanner.Site site) {
        d = design;
        var base = key(d);
        plan = SlabPlanner.plan(d, base, preview.begin(), site);
        key = plan.terrain() == null ? base : plan.terrain().bind(base);
        preview.publish(plan, key);
        check(preview.require(key) == plan);
    }

    private Map<BlockPos, String> visible() {
        var map = new HashMap<BlockPos, String>();
        for (var g : ghosts.getVisibleGhostBlocks(OWNER)) {
            var p = g.getPosition();
            check(map.put(new BlockPos((int) p.x, (int) g.getHeight(), (int) p.y), g.getBlockType()) == null);
        }
        return map;
    }

    private static final class WorldFixture implements BridgeBuild.Access {
        final Map<BlockPos, String> blocks = new HashMap<>();
        boolean valid = true;
        public boolean valid(Key k, boolean building) { return valid; }
        public String before(BlockPos pos) { return blocks.getOrDefault(pos, "minecraft:air"); }
        public boolean observed(BlockPos pos, String state) { return state.equals(before(pos)); }
    }

    private static void drain(BlockPlacementScheduler queue) {
        for (int i = 0; i < 256 && queue.isBusy(); i++) queue.tickForTest();
        check(!queue.isBusy());
    }

    void samePlan() {
        var snapshot = visible();
        check(snapshot.size() == plan.writes().size());
        for (var w : plan.writes())
            check(w.state().equals(snapshot.get(new BlockPos(w.x(), w.y(), w.z()))));
        var queue = new BlockPlacementScheduler();
        var world = new WorldFixture();
        queue.setBlockWriterForTest((pos, value) -> { world.blocks.put(pos, value); return true; });
        var build = new BridgeBuild(queue, world, key, "test");
        var history = new ArrayList<Command>();
        build.start(preview.require(key), preview.token(), history::add);
        drain(queue);
        check(world.blocks.equals(snapshot) && history.size() == 1 && build.result().isFullSuccess());
        history.getFirst().undo();
        drain(queue);
        check(world.blocks.values().stream().allMatch("minecraft:air"::equals));
        history.getFirst().redo();
        drain(queue);
        check(world.blocks.equals(snapshot));
    }

    void revised() {
        var changed = d.edit("change", d.alignment(), 70, d.section());
        reject("expired", () -> preview.require(key(changed)));
        check(visible().isEmpty());
    }

    void dimensions() {
        var other = new Key(key.project(), key.bridge(), key.revision(), "different", "nether", key.session(),
            key.projection(), key.terrain(), key.materials(), key.algorithm(), key.policy());
        reject("expired", () -> preview.require(other));
        check(visible().isEmpty());
    }

    void partial() {
        var queue = new BlockPlacementScheduler();
        var world = new WorldFixture();
        var writes = BridgeBuild.writes(plan);
        BlockPos failed = writes.get(3).pos(), late = writes.get(4).pos();
        var history = new ArrayList<Command>();
        queue.setBlockWriterForTest((pos, value) -> {
            if (pos.equals(failed)) return false;
            if (!pos.equals(late)) world.blocks.put(pos, value);
            return true;
        });
        var build = new BridgeBuild(queue, world, key, "partial");
        build.start(plan, preview.token(), history::add);
        BlockPos first = writes.getFirst().pos();
        world.blocks.put(first, "minecraft:oak_log[axis=z]");
        queue.tickForTest();
        check(history.isEmpty() && build.running());
        build.cancel();
        BlockPos foreign = new BlockPos(999, 77, 133);
        queue.enqueue(List.of(new BlockWrite(foreign, "minecraft:stone")), r -> check(r.success() == 1));
        drain(queue);
        check(build.result().cancelled() && build.result().success() == 38 && build.result().failed() == 1
            && build.result().unconfirmedIndices().equals(List.of(4))
            && build.result().failed() + build.result().unconfirmedIndices().size() == 2);
        check(history.size() == 1 && world.before(foreign).equals("minecraft:stone"));
        check(!world.blocks.containsKey(failed) && !world.blocks.containsKey(late));
        var after = new HashMap<>(world.blocks);
        world.blocks.put(failed, "minecraft:gold_block");
        history.getFirst().undo();
        drain(queue);
        check(world.before(first).equals("minecraft:oak_log[axis=z]"));
        check(world.before(failed).equals("minecraft:gold_block"));
        check(world.before(foreign).equals("minecraft:stone"));
        check(world.blocks.values().stream().filter("minecraft:air"::equals).count() == 37);
        history.getFirst().redo();
        drain(queue);
        after.put(failed, "minecraft:gold_block");
        check(world.blocks.equals(after));
    }

    void isolation() {
        ghosts.addGhostBlock(GhostBlockOwners.ROAD, BlockPos.ORIGIN, "minecraft:stone");
        preview.clear();
        check(visible().isEmpty() && ghosts.getVisibleGhostBlockCount(GhostBlockOwners.ROAD) == 1);
    }

    void lifecycle() {
        preview.clear();
        reject("expired", () -> preview.publish(plan, key));
        check(preview.current() == null && visible().isEmpty());
        var p = SlabPlanner.plan(d, key, preview.begin(), new Site());
        preview.publish(p, key);
        var other = new Key("different", key.bridge(), key.revision(), key.world(), key.dimension(), key.session(),
            key.projection(), key.terrain(), key.materials(), key.algorithm(), key.policy());
        reject("expired", () -> preview.require(other));
        check(visible().isEmpty());
    }

    public static void main(String[] args) {
        new PipelineChecks().samePlan();
        new PipelineChecks().revised();
        new PipelineChecks().dimensions();
        new PipelineChecks().partial();
        new PipelineChecks().isolation();
        new PipelineChecks().lifecycle();
        System.out.println("B114-B119 passed");
    }
}
