package com.plot.plugin.building;

import com.plot.api.shortcut.IShortcutListener;
import com.plot.utils.PlotI18n;

import java.util.function.Consumer;

/**
 * 建筑轮廓拾取进行中时优先消费 Esc，避免全局 Escape 仅清空选择而拾取会话仍保持激活。
 */
public final class BuildingPickEscapeShortcutListener implements IShortcutListener {
    private static final String ESCAPE = "escape";

    private final BuildingFootprintPickSession pickSession;
    private final Consumer<String> onCancelledStatus;

    public BuildingPickEscapeShortcutListener(BuildingFootprintPickSession pickSession) {
        this(pickSession, null);
    }

    public BuildingPickEscapeShortcutListener(
            BuildingFootprintPickSession pickSession,
            Consumer<String> onCancelledStatus) {
        this.pickSession = pickSession;
        this.onCancelledStatus = onCancelledStatus;
    }

    @Override
    public boolean onShortcutTriggered(String shortcut) {
        if (!ESCAPE.equalsIgnoreCase(shortcut)) {
            return false;
        }
        if (pickSession != null && pickSession.isActive()) {
            pickSession.cancel();
            if (onCancelledStatus != null) {
                onCancelledStatus.accept(PlotI18n.tr("plugin.building.pick_cancelled"));
            }
            return true;
        }
        return false;
    }

    @Override
    public int getPriority() {
        return 250;
    }

    @Override
    public String getDescription() {
        return PlotI18n.tr("plugin.building.pick_cancelled");
    }
}
