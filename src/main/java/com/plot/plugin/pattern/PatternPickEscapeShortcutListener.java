package com.plot.plugin.pattern;

import com.plot.api.shortcut.IShortcutListener;
import com.plot.utils.PlotI18n;

import java.util.function.Consumer;

/**
 * 图案区域拾取进行中时优先消费 Esc，避免全局 Escape 仅清空选择而拾取会话仍保持激活。
 */
public final class PatternPickEscapeShortcutListener implements IShortcutListener {
    private static final String ESCAPE = "escape";

    private final PatternRegionPickSession pickSession;
    private final Consumer<String> onCancelledStatus;

    public PatternPickEscapeShortcutListener(PatternRegionPickSession pickSession) {
        this(pickSession, null);
    }

    public PatternPickEscapeShortcutListener(
            PatternRegionPickSession pickSession,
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
                onCancelledStatus.accept(PlotI18n.tr("plugin.pattern.pick_cancelled"));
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
        return PlotI18n.tr("plugin.pattern.pick_cancelled");
    }
}
