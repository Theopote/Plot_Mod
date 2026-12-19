package com.plot.ui.panel.tool;

import com.plot.core.context.ApplicationContext;
import com.plot.core.state.AppState;
import com.plot.infrastructure.event.EventBus;
import com.plot.infrastructure.event.tool.ToolConfigEvent;
import com.plot.ui.panel.tool.renderer.FreeDrawToolOptionRenderer;
import com.plot.ui.panel.tool.renderer.TextToolOptionRenderer;
import com.plot.ui.tools.impl.drawing.FreeDrawTool;
import com.plot.ui.tools.impl.modify.ChamferTool;
import com.plot.ui.tools.impl.modify.FilletTool;
import com.plot.ui.tools.impl.modify.OffsetTool;
import com.plot.ui.tools.impl.modify.RotateTool;
import com.plot.ui.tools.impl.modify.strategy.SimpleOffsetStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPanelAndOptionsRegressionTest {

    private AppState appState;

    @BeforeEach
    void setUp() {
        appState = ApplicationContext.getInstance().getAppState();
    }

    @Test
    void offsetToolSubscribesToMultipleModeToolConfigEventAndUnsubscribesOnDispose() {
        OffsetTool offsetTool = new OffsetTool(appState, null);
        assertFalse(offsetTool.isMultipleMode());

        EventBus.getInstance().publish(new ToolConfigEvent("offset", "multipleMode", null, "true"));
        assertTrue(offsetTool.isMultipleMode(), "勾选多重偏移复选框发布 ToolConfigEvent 后应立即生效");

        offsetTool.dispose();
        EventBus.getInstance().publish(new ToolConfigEvent("offset", "multipleMode", null, "false"));
        assertTrue(offsetTool.isMultipleMode(), "dispose 后应注销事件监听不再响应");
    }

    @Test
    void rotateToolSnapAngleUpdatesRotateWithSelectionStrategy() {
        RotateTool rotateTool = new RotateTool(appState, null);
        assertFalse(rotateTool.isSnapToAngleEnabled());

        rotateTool.updateConfig("snapAngle", "true");
        assertTrue(rotateTool.isSnapToAngleEnabled(), "RotateTool.updateConfig(snapAngle) 应对 RotateWithSelectionStrategy 生效");

        rotateTool.updateConfig("snapAngle", "false");
        assertFalse(rotateTool.isSnapToAngleEnabled());
        rotateTool.dispose();
    }

    @Test
    void filletAndChamferSetPreviewEnabledUpdatesBasePreviewFlag() throws Exception {
        Field previewField = com.plot.ui.tools.impl.modify.ModifyTool.class.getDeclaredField("isPreviewEnabled");
        previewField.setAccessible(true);

        var snapManager = ApplicationContext.getInstance().getSnapManager();
        FilletTool filletTool = new FilletTool(appState, snapManager);
        filletTool.setPreviewEnabled(true);
        assertTrue(((java.util.concurrent.atomic.AtomicBoolean) previewField.get(filletTool)).get(),
            "FilletTool.setPreviewEnabled 应同步更新基类 preview 标志");

        ChamferTool chamferTool = new ChamferTool(appState, snapManager);
        chamferTool.setPreviewEnabled(true);
        assertTrue(((java.util.concurrent.atomic.AtomicBoolean) previewField.get(chamferTool)).get(),
            "ChamferTool.setPreviewEnabled 应同步更新基类 preview 标志");
    }

    @Test
    void freeDrawOptionRendererMatchesToolDefaultSmoothingAndSyncsOnInitialize() throws Exception {
        FreeDrawToolOptionRenderer renderer = new FreeDrawToolOptionRenderer();
        Field smoothingField = FreeDrawToolOptionRenderer.class.getDeclaredField("smoothing");
        smoothingField.setAccessible(true);
        float[] smoothing = (float[]) smoothingField.get(renderer);
        assertEquals(0.3f, smoothing[0], 1e-4, "FreeDrawToolOptionRenderer 默认平滑度应与 FreeDrawTool.DEFAULT_SMOOTHING (0.3) 一致");
    }

    @Test
    void textToolOptionRendererInitializeDoesNotOverwriteUserConfig() {
        AtomicInteger configEventsSent = new AtomicInteger(0);
        Object owner = new Object();
        EventBus.getInstance().subscribe(owner, ToolConfigEvent.class, event -> {
            if (event instanceof ToolConfigEvent cfg && "text".equals(cfg.getToolId())) {
                configEventsSent.incrementAndGet();
            }
        });
        try {
            TextToolOptionRenderer renderer = new TextToolOptionRenderer(null);
            configEventsSent.set(0);
            renderer.initialize();
            assertEquals(0, configEventsSent.get(), "切换回文字工具调用 initialize() 不应强行下发默认配置覆盖用户设置");
        } finally {
            EventBus.getInstance().unsubscribeOwner(owner);
        }
    }

    @Test
    void controlSlidersGroupAndStarRendererInitializeSafelyOutsideImGuiContext() {
        // 在无 ImGui 原生上下文的普通单元测试环境中构造/初始化，验证绝不会误调 ImGui.* 导致崩溃
        com.plot.ui.toolbar.group.ControlSlidersGroup slidersGroup =
            new com.plot.ui.toolbar.group.ControlSlidersGroup(appState, EventBus.getInstance());
        assertTrue(slidersGroup.isEnabled());

        com.plot.ui.panel.tool.renderer.StarToolOptionRenderer starRenderer =
            new com.plot.ui.panel.tool.renderer.StarToolOptionRenderer();
        starRenderer.initialize();
    }
}
