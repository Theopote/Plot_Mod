package com.plot.plugin.powerline;

import com.plot.api.shortcut.IShortcutListener;
import com.plot.core.state.AppState;
import com.plot.utils.PlotI18n;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 电力线路路径拾取进行中时优先消费 Esc，避免全局 Escape 仅清空选择而拾取会话仍保持激活。
 */
public final class PowerLinePickEscapeShortcutListener implements IShortcutListener {
    private static final String ESCAPE = "escape";

    private final PowerLinePathPickSession pickSession;
    private final Supplier<AppState> appStateSupplier;
    private final Consumer<String> onCancelledStatus;

    public PowerLinePickEscapeShortcutListener(PowerLinePathPickSession pickSession) {
        this(pickSession, null, null);
    }

    public PowerLinePickEscapeShortcutListener(
            PowerLinePathPickSession pickSession,
            Supplier<AppState> appStateSupplier,
            Consumer<String> onCancelledStatus) {
        this.pickSession = pickSession;
        this.appStateSupplier = appStateSupplier;
        this.onCancelledStatus = onCancelledStatus;
    }

    @Override
    public boolean onShortcutTriggered(String shortcut) {
        if (!ESCAPE.equalsIgnoreCase(shortcut)) {
            return false;
        }
        if (pickSession != null && pickSession.isActive()) {
            AppState appState = appStateSupplier != null ? appStateSupplier.get() : null;
            pickSession.cancel(appState);
            if (onCancelledStatus != null) {
                onCancelledStatus.accept(PlotI18n.status("status.plot.powerline.pick_path_cancelled"));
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
        return PlotI18n.status("status.plot.powerline.pick_path_cancelled");
    }
}
