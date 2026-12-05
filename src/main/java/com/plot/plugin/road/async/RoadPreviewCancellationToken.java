package com.plot.plugin.road.async;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * APA07: 可向下传递给预览准备、单边/路口/隧道连通/聚合/验收与 Ghost 上传阶段的协作式取消令牌。
 */
public final class RoadPreviewCancellationToken {
    private static final RoadPreviewCancellationToken NONE = new RoadPreviewCancellationToken(false);

    private final boolean cancellable;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile String reason = "";
    private volatile long cancelledAtNanos;

    public RoadPreviewCancellationToken() {
        this(true);
    }

    private RoadPreviewCancellationToken(boolean cancellable) {
        this.cancellable = cancellable;
    }

    public static RoadPreviewCancellationToken none() {
        return NONE;
    }

    public boolean cancel(String reason) {
        if (!cancellable) {
            return false;
        }
        if (cancelled.compareAndSet(false, true)) {
            this.reason = reason != null ? reason : "cancelled";
            this.cancelledAtNanos = System.nanoTime();
            return true;
        }
        return false;
    }

    public boolean cancel() {
        return cancel("cancelled");
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public String reason() {
        return reason;
    }

    public long cancelledAtNanos() {
        return cancelledAtNanos;
    }

    public void throwIfCancelled() {
        if (cancelled.get()) {
            throw new CancellationException("Road preview cancelled: " + reason);
        }
    }
}
