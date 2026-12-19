package com.plot.ui.tools.impl.modify;

import com.plot.core.graphics.DrawContext;
import com.plot.ui.component.Icons;
import com.plot.api.state.IAppState;
import com.plot.api.snap.ISnapManager;
import com.plot.ui.tools.impl.modify.strategy.OffsetStrategy;
import com.plot.ui.tools.impl.modify.strategy.IModifyStrategy;
import com.plot.ui.tools.impl.modify.strategy.SimpleOffsetStrategy;
// import com.plot.ui.tools.impl.modify.helper.OffsetHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 偏移工具 - 策略模式版本
 * 
 * <p>用于创建图形的偏移副本，支持：</p>
 * <ul>
 *   <li>距离偏移：指定偏移距离</li>
 *   <li>穿点偏移：通过点击确定偏移位置</li>
 *   <li>多重偏移：连续偏移多个对象</li>
 *   <li>实时预览：显示偏移效果</li>
 *   <li>观察者模式：配置变化时自动通知UI</li>
 * </ul>
 * 
 * @author Plot Team
 * @version 2.2 - PropertyChangeSupport版本
 */
public class OffsetTool extends ModifyTool {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffsetTool.class);
    
    // 配置键常量
    private static final String CONFIG_KEY_DISTANCE = "distance";
    private static final String CONFIG_KEY_MODE = "mode";
    private static final String CONFIG_KEY_MULTIPLE_MODE = "multipleMode";
    private boolean multipleMode = false;
    
    /**
     * 构造函数（推荐方式 - 依赖注入）
     * @param appState 应用状态管理器
     * @param snapManager 吸附管理器
     */
    public OffsetTool(IAppState appState, ISnapManager snapManager) {
        super("offset", Icons.OFFSET_IDENTIFIER,
              appState, snapManager);
        com.plot.infrastructure.event.EventBus.getInstance().subscribe(
            this,
            com.plot.infrastructure.event.tool.ToolConfigEvent.class,
            event -> {
                if (event instanceof com.plot.infrastructure.event.tool.ToolConfigEvent cfg
                        && "offset".equals(cfg.getToolId())) {
                    updateConfig(cfg.getConfigKey(), cfg.getValue() != null ? String.valueOf(cfg.getValue()) : null);
                }
            }
        );
        LOGGER.info("OffsetTool 已创建");
    }

    @Override
    public void dispose() {
        com.plot.infrastructure.event.EventBus.getInstance().unsubscribeOwner(this);
        super.dispose();
    }


    @Override
    protected IModifyStrategy createStrategy() {
        // 使用简化版两点偏移线段策略
        return new com.plot.ui.tools.impl.modify.strategy.SimpleOffsetStrategy();
    }

    @Override
    protected String getInitialStatusMessage() {
        return "status.plot.offset.initial";
    }

    @Override
    protected void renderPreview(DrawContext context) {
        IModifyStrategy strategy = getStrategy();
        if (strategy != null) {
            strategy.renderPreview(context);
        }
    }

    @Override
    public void updateConfig(String key, String value) {
        try {
            IModifyStrategy strategy = getStrategy();

            if (strategy instanceof OffsetStrategy offsetStrategy) {
                switch (key) {
                    case CONFIG_KEY_DISTANCE -> {
                        double newDistance = Double.parseDouble(value);
                        offsetStrategy.setDistance(newDistance);
                    }
                    case CONFIG_KEY_MULTIPLE_MODE -> {
                        boolean modeVal = Boolean.parseBoolean(value);
                        this.multipleMode = modeVal;
                        offsetStrategy.setMultipleMode(modeVal);
                    }
                    case CONFIG_KEY_MODE -> {
                        if ("DISTANCE".equals(value)) {
                            offsetStrategy.setCurrentMode(OffsetStrategy.OffsetMode.DISTANCE);
                        } else if ("THROUGH_POINT".equals(value)) {
                            offsetStrategy.setCurrentMode(OffsetStrategy.OffsetMode.THROUGH_POINT);
                        }
                    }
                    default -> LOGGER.debug("未知的配置键: {}", key);
                }
                return;
            }

            if (strategy instanceof SimpleOffsetStrategy simpleOffsetStrategy) {
                if (CONFIG_KEY_MULTIPLE_MODE.equals(key)) {
                    boolean modeVal = Boolean.parseBoolean(value);
                    this.multipleMode = modeVal;
                    simpleOffsetStrategy.setMultipleMode(modeVal);
                } else {
                    LOGGER.debug("SimpleOffsetStrategy 暂不支持配置项: {} = {}", key, value);
                }
                return;
            }

            LOGGER.debug("当前偏移策略不支持配置更新: {}", strategy != null ? strategy.getClass().getSimpleName() : "null");
        } catch (NumberFormatException e) {
            LOGGER.warn("无效的配置值: {} = {}", key, value);
        } catch (Exception e) {
            LOGGER.error("更新配置失败: {} = {}", key, value, e);
        }
    }

    public boolean isMultipleMode() {
        return multipleMode;
    }

    /**
     * 获取当前偏移模式
     * @return 当前偏移模式
     */
    public OffsetStrategy.OffsetMode getCurrentMode() {
        IModifyStrategy strategy = getStrategy();
        if (strategy instanceof OffsetStrategy offsetStrategy) {
            return offsetStrategy.getCurrentMode();
        }
        return OffsetStrategy.OffsetMode.DISTANCE;
    }
}
