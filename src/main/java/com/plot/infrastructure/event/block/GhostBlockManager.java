package com.plot.infrastructure.event.block;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.GhostBlockOwners;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.Events;
import com.plot.utils.PlotI18n;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 幽灵方块管理器
 * 负责管理各插件及线转方块生成的预览方块。
 * <p>
 * Phase 2.6.4.4 (G44-01/02/03):
 * <ul>
 *   <li>移除冗余 {@code CopyOnWriteArrayList<String> blockIds}，消除批量写入/清理的 O(N²) 数组复制；</li>
 *   <li>所有按 Owner 查询（{@link #getVisibleGhostBlocks(String)} / {@link #getVisibleGhostBlockCount(String)}）均走 {@code ownerBlockIds} 索引，时间复杂度 O(owner blocks)；</li>
 *   <li>维护按 Owner 隔离的版本化不可变可见快照缓存，命中时 O(1) 零分配返回，修改某 Owner 不使其他 Owner 缓存失效；</li>
 *   <li>批量写入、批量替换与按 Owner 清理均在单次批次锁内原子更新两套索引与版本号。</li>
 * </ul>
 */
public class GhostBlockManager implements com.plot.api.world.IGhostBlockService {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/GhostBlockManager");
    private static GhostBlockManager INSTANCE;

    private final EventBus eventBus;

    /** 统一协调 ghostBlocks、ownerBlockIds 与版本快照缓存的原子一致性。 */
    private final Object mutationLock = new Object();
    private final Map<String, GhostBlock> ghostBlocks = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> ownerBlockIds = new ConcurrentHashMap<>();
    private final Map<String, OwnerSnapshotState> ownerSnapshots = new ConcurrentHashMap<>();
    private final AtomicLong ghostIdSequence = new AtomicLong();
    private final AtomicLong globalVersion = new AtomicLong();
    private volatile List<GhostBlock> cachedAllVisibleSnapshot = List.of();
    private volatile long cachedAllVisibleVersion = 0L;

    private boolean renderingEnabled = true;
    private float opacity = 0.45f;

    private static final class OwnerSnapshotState {
        volatile long version = 0L;
        volatile List<GhostBlock> visibleSnapshot = List.of();
        volatile long snapshotVersion = 0L;

        void invalidate() {
            version++;
            visibleSnapshot = null;
        }
    }

    public static class GhostBlock {
        private final String id;
        private final String ownerId;
        private final Vec2d position;
        private final double height;
        private final String blockType;
        private volatile boolean visible;
        private final GhostBlockManager manager;

        private GhostBlock(
                String id,
                String ownerId,
                Vec2d position,
                double height,
                String blockType,
                GhostBlockManager manager) {
            this.id = id;
            this.ownerId = ownerId != null ? ownerId : GhostBlockOwners.LEGACY;
            this.position = position;
            this.height = height;
            this.blockType = blockType;
            this.visible = true;
            this.manager = manager;
        }

        public String getId() { return id; }
        public String getOwnerId() { return ownerId; }
        public Vec2d getPosition() { return position; }
        public double getHeight() { return height; }
        public String getBlockType() { return blockType; }
        public boolean isVisible() { return visible; }

        public void setVisible(boolean visible) {
            if (this.visible == visible) {
                return;
            }
            this.visible = visible;
            if (manager != null) {
                manager.onBlockVisibilityChanged(ownerId);
            }
        }

        public Block getBlock() {
            try {
                String namespace = "minecraft";
                String path = blockType;

                if (blockType.contains(":")) {
                    String[] parts = blockType.split(":", 2);
                    namespace = parts[0];
                    path = parts[1];
                }

                Identifier blockIdentifier = Identifier.of(namespace, path);
                Block block = Registries.BLOCK.get(blockIdentifier);
                return block != Blocks.AIR ? block : Blocks.WHITE_WOOL;
            } catch (Exception e) {
                LOGGER.warn("解析幽灵方块类型失败: {}, 使用默认方块", blockType, e);
                return Blocks.WHITE_WOOL;
            }
        }

        @Override
        public String toString() {
            return String.format(
                "GhostBlock[id=%s, owner=%s, pos=(%.2f,%.2f), height=%.2f, type=%s, visible=%b]",
                id, ownerId, position.x, position.y, height, blockType, visible);
        }
    }

    public static GhostBlockManager getInstance() {
        if (INSTANCE == null) {
            INSTANCE = new GhostBlockManager(EventBus.getInstance());
        }
        return INSTANCE;
    }

    /** 测试或隔离基准专用实例，不污染全局单例与 EventBus。 */
    public static GhostBlockManager createIsolatedForTest() {
        return new GhostBlockManager(null);
    }

    private GhostBlockManager(EventBus eventBus) {
        this.eventBus = eventBus;
        if (eventBus != null) {
            LOGGER.info("幽灵方块管理器已初始化");
        }
    }

    @Override
    public void addGhostBlock(Vec2d position, double height, String blockType) {
        addGhostBlock(GhostBlockOwners.LEGACY, position, height, blockType);
    }

    @Override
    public void addGhostBlock(String ownerId, Vec2d position, double height, String blockType) {
        if (position == null || blockType == null) {
            return;
        }
        String resolvedOwner = resolveOwner(ownerId);
        String id = generateGhostBlockId();
        GhostBlock ghostBlock = new GhostBlock(id, resolvedOwner, position, height, blockType, this);

        synchronized (mutationLock) {
            ghostBlocks.put(id, ghostBlock);
            ownerBlockIds.computeIfAbsent(resolvedOwner, ignored -> ConcurrentHashMap.newKeySet()).add(id);
            invalidateOwnerLocked(resolvedOwner);
        }
    }

    @Override
    public void addGhostBlock(BlockPos position, String blockType) {
        addGhostBlock(GhostBlockOwners.LEGACY, position, blockType);
    }

    @Override
    public void addGhostBlock(String ownerId, BlockPos position, String blockType) {
        if (position == null || blockType == null) {
            return;
        }
        addGhostBlock(ownerId, new Vec2d(position.getX(), position.getZ()), position.getY(), blockType);
    }

    @Override
    public void addGhostBlocks(Map<BlockPos, String> blocks) {
        addGhostBlocks(GhostBlockOwners.LEGACY, blocks);
    }

    @Override
    public void addGhostBlocks(String ownerId, Map<BlockPos, String> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return;
        }
        String resolvedOwner = resolveOwner(ownerId);
        synchronized (mutationLock) {
            int added = addGhostBlocksLocked(resolvedOwner, blocks);
            if (added > 0) {
                invalidateOwnerLocked(resolvedOwner);
            }
        }
    }

    @Override
    public void replaceGhostBlocks(String ownerId, Map<BlockPos, String> blocks) {
        String resolvedOwner = resolveOwner(ownerId);
        synchronized (mutationLock) {
            int removed = clearGhostBlocksLocked(resolvedOwner);
            int added = (blocks != null && !blocks.isEmpty())
                ? addGhostBlocksLocked(resolvedOwner, blocks)
                : 0;
            if (removed > 0 || added > 0) {
                invalidateOwnerLocked(resolvedOwner);
            }
        }
    }

    public void removeGhostBlock(String id) {
        if (id == null) {
            return;
        }
        synchronized (mutationLock) {
            GhostBlock removed = ghostBlocks.remove(id);
            if (removed != null) {
                String owner = removed.getOwnerId();
                Set<String> owned = ownerBlockIds.get(owner);
                if (owned != null) {
                    owned.remove(id);
                    if (owned.isEmpty()) {
                        ownerBlockIds.remove(owner, owned);
                    }
                }
                invalidateOwnerLocked(owner);
            }
        }
    }

    @Override
    public void clearGhostBlocks(String ownerId) {
        String resolvedOwner = resolveOwner(ownerId);
        int count;
        synchronized (mutationLock) {
            count = clearGhostBlocksLocked(resolvedOwner);
            if (count > 0) {
                invalidateOwnerLocked(resolvedOwner);
            }
        }
        if (count > 0) {
            LOGGER.debug("已清空 owner={} 的幽灵方块，共 {} 个", resolvedOwner, count);
        }
    }

    @Override
    public void clearAllGhostBlocks() {
        int count = 0;
        try {
            synchronized (mutationLock) {
                count = ghostBlocks.size();
                if (count == 0) {
                    return;
                }
                ghostBlocks.clear();
                ownerBlockIds.clear();
                for (OwnerSnapshotState state : ownerSnapshots.values()) {
                    state.version++;
                    state.visibleSnapshot = List.of();
                    state.snapshotVersion = state.version;
                }
                long gv = globalVersion.incrementAndGet();
                cachedAllVisibleSnapshot = List.of();
                cachedAllVisibleVersion = gv;
            }
            LOGGER.info("已清空所有幽灵方块，共清理 {} 个", count);
        } catch (Throwable t) {
            LOGGER.error("清空幽灵方块集合时发生异常", t);
            return;
        }

        if (eventBus != null) {
            try {
                eventBus.publish(new Events.StatusMessageEvent("GhostBlockManager",
                    PlotI18n.status("status.plot.ghost.cleared", count)));
            } catch (Throwable t) {
                LOGGER.error("发布幽灵方块清理状态失败", t);
            }
        }
    }

    public List<GhostBlock> getVisibleGhostBlocks() {
        long gv = globalVersion.get();
        List<GhostBlock> cached = cachedAllVisibleSnapshot;
        if (cached != null && cachedAllVisibleVersion == gv) {
            return cached;
        }
        synchronized (mutationLock) {
            gv = globalVersion.get();
            cached = cachedAllVisibleSnapshot;
            if (cached != null && cachedAllVisibleVersion == gv) {
                return cached;
            }
            if (ghostBlocks.isEmpty()) {
                cachedAllVisibleSnapshot = List.of();
                cachedAllVisibleVersion = gv;
                return List.of();
            }
            List<GhostBlock> visible = new ArrayList<>(ghostBlocks.size());
            for (GhostBlock block : ghostBlocks.values()) {
                if (block != null && block.isVisible()) {
                    visible.add(block);
                }
            }
            List<GhostBlock> immutable = List.copyOf(visible);
            cachedAllVisibleSnapshot = immutable;
            cachedAllVisibleVersion = gv;
            return immutable;
        }
    }

    /** 仅返回指定 owner 的可见幽灵方块（O(1) 命中版本化不可变快照；未命中时仅扫描该 owner 索引，O(owner blocks)）。 */
    public List<GhostBlock> getVisibleGhostBlocks(String ownerId) {
        String resolvedOwner = resolveOwner(ownerId);
        OwnerSnapshotState state = ownerSnapshots.get(resolvedOwner);
        if (state == null) {
            return List.of();
        }
        long ver = state.version;
        List<GhostBlock> cached = state.visibleSnapshot;
        if (cached != null && state.snapshotVersion == ver) {
            return cached;
        }
        synchronized (mutationLock) {
            ver = state.version;
            cached = state.visibleSnapshot;
            if (cached != null && state.snapshotVersion == ver) {
                return cached;
            }
            Set<String> ids = ownerBlockIds.get(resolvedOwner);
            if (ids == null || ids.isEmpty()) {
                state.visibleSnapshot = List.of();
                state.snapshotVersion = ver;
                return List.of();
            }
            List<GhostBlock> visible = new ArrayList<>(ids.size());
            for (String id : ids) {
                GhostBlock block = ghostBlocks.get(id);
                if (block != null && block.isVisible()) {
                    visible.add(block);
                }
            }
            List<GhostBlock> immutable = List.copyOf(visible);
            state.visibleSnapshot = immutable;
            state.snapshotVersion = ver;
            return immutable;
        }
    }

    @Override
    public int getVisibleGhostBlockCount() {
        return getVisibleGhostBlocks().size();
    }

    @Override
    public int getVisibleGhostBlockCount(String ownerId) {
        return getVisibleGhostBlocks(ownerId).size();
    }

    /** 返回指定 Owner 的变更版本号（仅该 Owner 或全局清空时递增，不因其他 Owner 变更而递增）。 */
    public long getOwnerVersion(String ownerId) {
        OwnerSnapshotState state = ownerSnapshots.get(resolveOwner(ownerId));
        return state != null ? state.version : 0L;
    }

    /** 返回全局变更版本号。 */
    public long getGlobalVersion() {
        return globalVersion.get();
    }

    /** 诊断/测试用：校验 ghostBlocks 与 ownerBlockIds 两套索引完全一致。 */
    public boolean areIndicesConsistent() {
        synchronized (mutationLock) {
            int indexedTotal = 0;
            for (Map.Entry<String, Set<String>> entry : ownerBlockIds.entrySet()) {
                String owner = entry.getKey();
                Set<String> ids = entry.getValue();
                if (ids == null || ids.isEmpty()) {
                    return false;
                }
                for (String id : ids) {
                    GhostBlock block = ghostBlocks.get(id);
                    if (block == null || !owner.equals(block.getOwnerId())) {
                        return false;
                    }
                    indexedTotal++;
                }
            }
            return indexedTotal == ghostBlocks.size();
        }
    }

    public boolean isRenderingEnabled() {
        return renderingEnabled;
    }

    public float getOpacity() {
        return opacity;
    }

    public void setOpacity(float opacity) {
        this.opacity = Math.max(0.0f, Math.min(1.0f, opacity));
        LOGGER.debug("幽灵方块透明度设置: {}", this.opacity);
    }

    private int addGhostBlocksLocked(String resolvedOwner, Map<BlockPos, String> blocks) {
        Set<String> owned = ownerBlockIds.computeIfAbsent(
            resolvedOwner, ignored -> ConcurrentHashMap.newKeySet(Math.max(16, blocks.size())));
        int added = 0;
        for (Map.Entry<BlockPos, String> entry : blocks.entrySet()) {
            BlockPos position = entry.getKey();
            String blockType = entry.getValue();
            if (position == null || blockType == null) {
                continue;
            }
            String id = generateGhostBlockId();
            GhostBlock ghostBlock = new GhostBlock(
                id,
                resolvedOwner,
                new Vec2d(position.getX(), position.getZ()),
                position.getY(),
                blockType,
                this);
            ghostBlocks.put(id, ghostBlock);
            owned.add(id);
            added++;
        }
        if (owned.isEmpty()) {
            ownerBlockIds.remove(resolvedOwner, owned);
        }
        return added;
    }

    private int clearGhostBlocksLocked(String resolvedOwner) {
        Set<String> ids = ownerBlockIds.remove(resolvedOwner);
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String id : ids) {
            if (ghostBlocks.remove(id) != null) {
                count++;
            }
        }
        return count;
    }

    private void onBlockVisibilityChanged(String ownerId) {
        synchronized (mutationLock) {
            invalidateOwnerLocked(resolveOwner(ownerId));
        }
    }

    private void invalidateOwnerLocked(String resolvedOwner) {
        OwnerSnapshotState state = ownerSnapshots.computeIfAbsent(resolvedOwner, ignored -> new OwnerSnapshotState());
        state.invalidate();
        globalVersion.incrementAndGet();
        cachedAllVisibleSnapshot = null;
    }

    private String generateGhostBlockId() {
        return "ghost_" + ghostIdSequence.incrementAndGet();
    }

    private static String resolveOwner(String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return GhostBlockOwners.LEGACY;
        }
        return ownerId;
    }
}
