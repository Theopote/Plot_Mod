package com.plot.infrastructure.event.block;

import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.PlacementReadiness;
import com.plot.core.block.BlockIdNormalizer;
import com.plot.core.terrain.EngineeringTerrainService;
import com.plot.core.block.BlockNormalizationResult;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.base.Event;
import com.plot.infrastructure.event.Events;
import com.plot.utils.PlotI18n;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * 方块投影事件处理器
 * 负责处理方块投影事件，在Minecraft世界中放置方块
 */
public class BlockProjectionHandler implements IBlockProjectionService {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/BlockProjectionHandler");
    private static BlockProjectionHandler INSTANCE;
    private final EventBus eventBus;

    public static class ProjectionResult {
        private final boolean success;
        private final String message;
        private final BlockPos finalPos;
        private final String normalizedBlockId;
        private final String previousBlockId;

        public ProjectionResult(boolean success, String message, BlockPos finalPos, String normalizedBlockId, String previousBlockId) {
            this.success = success;
            this.message = message;
            this.finalPos = finalPos;
            this.normalizedBlockId = normalizedBlockId;
            this.previousBlockId = previousBlockId;
        }

        public boolean isSuccess() {
            return success;
        }

        public String getMessage() {
            return message;
        }

        public BlockPos getFinalPos() {
            return finalPos;
        }

        public String getNormalizedBlockId() {
            return normalizedBlockId;
        }

        public String getPreviousBlockId() {
            return previousBlockId;
        }
    }

    /**
     * 检查当前客户端是否具备通过 /setblock 修改世界的前置条件
     */
    @Override
    public PlacementReadiness checkWorldModificationReadiness() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.world == null) {
            return PlacementReadiness.fail(PlotI18n.status("status.plot.projection.client_not_ready"));
        }

        PlayerEntity player = client.player;
        if (!player.getAbilities().creativeMode) {
            return PlacementReadiness.fail(PlotI18n.status("status.plot.projection.creative_required"));
        }

        if (!hasSetblockCommandPermission(client, player)) {
            return PlacementReadiness.fail(PlotI18n.status("status.plot.projection.command_permission_required"));
        }

        return PlacementReadiness.ok();
    }

    static boolean hasSetblockCommandPermission(MinecraftClient client, PlayerEntity player) {
        if (player.hasPermissionLevel(2)) {
            return true;
        }

        MinecraftServer server = client.getServer();
        if (server == null) {
            return false;
        }

        if (server.isDedicated()) {
            return false;
        }

        return server.getSaveProperties().areCommandsAllowed();
    }

    /**
     * 获取单例实例
     */
    public static BlockProjectionHandler getInstance() {
        if (INSTANCE == null) {
            INSTANCE = new BlockProjectionHandler();
        }
        return INSTANCE;
    }

    /**
     * 私有构造函数
     */
    private BlockProjectionHandler() {
        this.eventBus = EventBus.getInstance();
        registerEventListeners();
    }

    /**
     * 注册事件监听器
     */
    private void registerEventListeners() {
        eventBus.subscribe(this, BlockProjectionEvent.class, this::handleBlockProjectionEvent);
    }

    /**
     * 处理方块投影事件
     */
    private void handleBlockProjectionEvent(Event event) {
        if (!(event instanceof BlockProjectionEvent blockEvent)) {
            return;
        }

        LOGGER.info("收到方块投影事件: blockId={}, x={}, y={}, z={}, rotation={}, preview={}",
                blockEvent.getBlockId(), blockEvent.getX(), blockEvent.getY(), blockEvent.getZ(),
                blockEvent.getRotation(), blockEvent.isPreview());

        ProjectionResult result = projectBlockWithResult(
                blockEvent.getBlockId(),
                blockEvent.getX(),
                blockEvent.getY(),
                blockEvent.getZ(),
                blockEvent.getProjectionMode(),
                blockEvent.getElevation(),
                blockEvent.isPreview()
        );

        if (!result.isSuccess()) {
            LOGGER.warn("方块投影失败: {}", result.getMessage());
            eventBus.publish(new Events.WarningEvent("BlockProjectionHandler", result.getMessage()));
        }
    }

    public ProjectionResult projectBlockWithResult(
            String blockId,
            double xInput,
            double yInput,
            double zInput,
            BlockProjectionEvent.ProjectionMode projectionMode,
            Integer elevation,
            boolean preview
    ) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.world == null) {
            return new ProjectionResult(false, PlotI18n.status("status.plot.projection.client_not_ready"), null, null, null);
        }

        PlayerEntity player = client.player;
        World world = client.world;

        BlockNormalizationResult normalized = BlockIdNormalizer.normalize(blockId, false);
        if (!normalized.valid()) {
            return new ProjectionResult(
                false,
                PlotI18n.status("status.plot.projection.unknown_block", blockId),
                null,
                null,
                null);
        }
        String normalizedBlockId = normalized.normalized();
        int x = (int) Math.round(xInput);
        int y = (int) Math.round(yInput);
        int z = (int) Math.round(zInput);

        if (preview) {
            BlockPos previewPos = new BlockPos(x, y, z);
            LOGGER.info("预览方块: {} 在位置 {}", normalizedBlockId, previewPos);
            return new ProjectionResult(true, PlotI18n.status("status.plot.projection.preview_success"), previewPos, normalizedBlockId, null);
        }

        BlockProjectionEvent.ProjectionMode mode = projectionMode == null
                ? BlockProjectionEvent.ProjectionMode.GROUND
                : projectionMode;

        BlockPos finalPos;
        if (mode == BlockProjectionEvent.ProjectionMode.ELEVATION) {
            int targetY = elevation != null ? elevation : y;
            finalPos = new BlockPos(x, targetY, z);
        } else {
            // 地面模式：按列顶向下找落点，相当于从高处落到地表，不使用幽灵预览标高。
            finalPos = findGroundPlacementPosition(world, x, z);
        }

        String validationError = validatePlacementContext(player, world, finalPos);
        if (validationError != null) {
            return new ProjectionResult(false, validationError, finalPos, normalizedBlockId, null);
        }

        String previousBlockId = getBlockIdAt(finalPos);
        boolean placed = sendSetBlockCommand(client, finalPos, normalizedBlockId);
        if (!placed) {
            return new ProjectionResult(false,
                    PlotI18n.status("status.plot.projection.place_failed", finalPos.getX(), finalPos.getY(), finalPos.getZ()),
                    finalPos,
                    normalizedBlockId,
                    previousBlockId);
        }

        return new ProjectionResult(true, PlotI18n.status("status.plot.projection.success"), finalPos, normalizedBlockId, previousBlockId);
    }

    @Override
    public boolean setBlockAt(BlockPos pos, String blockId) {
        if (pos == null) {
            return false;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.world == null) {
            return false;
        }

        BlockNormalizationResult normalized = BlockIdNormalizer.normalize(blockId, true);
        if (!normalized.valid()) {
            LOGGER.warn("setBlockAt失败: 未知方块 {} ({})", blockId, normalized.error());
            return false;
        }
        String validationError = validatePlacementContext(client.player, client.world, pos);
        if (validationError != null) {
            LOGGER.warn("setBlockAt失败: {}", validationError);
            return false;
        }

        return sendSetBlockCommand(client, pos, normalized.normalized());
    }

    @Override
    public String getBlockIdAt(BlockPos pos) {
        return com.plot.core.block.BlockSpec.parse(getSetBlockArgumentAt(pos)).blockId();
    }

    @Override
    public String getSetBlockArgumentAt(BlockPos pos) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || pos == null) {
            return "minecraft:air";
        }

        try {
            return com.plot.core.block.BlockStateSanitizer
                .specFromBlockState(client.world.getBlockState(pos))
                .toSetBlockArgument();
        } catch (Exception e) {
            LOGGER.warn("读取方块状态失败: {}", pos, e);
            return "minecraft:air";
        }
    }

    @Override
    public boolean canPlaceAt(BlockPos pos) {
        MinecraftClient client = MinecraftClient.getInstance();
        return client != null && validatePlacementContext(client.player, client.world, pos) == null;
    }

    private String validatePlacementContext(PlayerEntity player, World world, BlockPos finalPos) {
        if (player == null || world == null || finalPos == null) {
            return PlotI18n.status("status.plot.projection.client_not_ready");
        }

        double distanceToPlayer = Math.sqrt(
                Math.pow(finalPos.getX() - player.getX(), 2) +
                        Math.pow(finalPos.getZ() - player.getZ(), 2)
        );

        if (distanceToPlayer > 256) {
            return PlotI18n.status("status.plot.projection.too_far",
                    finalPos.getX(), finalPos.getY(), finalPos.getZ(), distanceToPlayer);
        }

        int chunkX = finalPos.getX() >> 4;
        int chunkZ = finalPos.getZ() >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            return PlotI18n.status("status.plot.projection.chunk_not_loaded",
                    finalPos.getX(), finalPos.getY(), finalPos.getZ());
        }

        if (!player.getAbilities().creativeMode) {
            return PlotI18n.status("status.plot.projection.creative_required");
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && !hasSetblockCommandPermission(client, player)) {
            return PlotI18n.status("status.plot.projection.command_permission_required");
        }

        return null;
    }

    private boolean sendSetBlockCommand(MinecraftClient client, BlockPos pos, String blockId) {
        try {
            String command = String.format(
                "setblock %d %d %d %s",
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                blockId);
            LOGGER.debug("执行命令: {}", command);
            Objects.requireNonNull(client.getNetworkHandler()).sendChatCommand(command);
            return true;
        } catch (Exception e) {
            LOGGER.error("发送setblock命令失败", e);
            return false;
        }
    }

    /**
     * 地面投影落点：从该列最高可见方块向下扫描，相当于自高处落到地表。
     * <p>
     * 不依赖幽灵方块预览标高（预览标高会随相机高度变化，从该高度向下扫可能落到地下或错层）。
     * <ul>
     *   <li>水面：放在流体方块上方；</li>
     *   <li>植物/装饰/积雪层：直接替换；</li>
     *   <li>其他实心方块：放在方块上方。</li>
     * </ul>
     */
    private BlockPos findGroundPlacementPosition(World world, int x, int z) {
        EngineeringTerrainService terrain = EngineeringTerrainService.of(world);
        int topY = terrain.sampleRawSurface(x, z);
        int bottomY = world.getBottomY();

        for (int currentY = topY; currentY >= bottomY; currentY--) {
            BlockPos checkPos = new BlockPos(x, currentY, z);

            try {
                var blockState = world.getBlockState(checkPos);
                if (blockState == null || blockState.isAir()) {
                    continue;
                }

                if (!blockState.getFluidState().isEmpty()) {
                    return checkPos.up();
                }

                if (shouldReplaceAtSamePosition(world, checkPos, blockState)) {
                    return checkPos;
                }

                if (blockState.isSolidBlock(world, checkPos)) {
                    return checkPos.up();
                }
            } catch (Exception e) {
                LOGGER.warn("检查位置 {} 时发生错误: {}", checkPos, e.getMessage());
            }
        }

        BlockPos bottomPos = new BlockPos(x, bottomY + 1, z);
        LOGGER.warn("未找到合适放置点，使用底部位置: {}", bottomPos);
        return bottomPos;
    }

    private boolean shouldReplaceAtSamePosition(World world, BlockPos pos, net.minecraft.block.BlockState blockState) {
        if (blockState == null) {
            return false;
        }

        // 积雪层：忽略并直接替换。
        if (blockState.getBlock() == Blocks.SNOW) {
            return true;
        }

        // 雪块：不替换，视作地面。
        if (blockState.getBlock() == Blocks.SNOW_BLOCK) {
            return false;
        }

        // 植物：直接替换。
        if (blockState.getBlock() instanceof net.minecraft.block.PlantBlock) {
            return true;
        }

        // 其他装饰：非实心则直接替换。
        try {
            return !blockState.isSolidBlock(world, pos);
        } catch (Exception e) {
            return false;
        }
    }
} 
