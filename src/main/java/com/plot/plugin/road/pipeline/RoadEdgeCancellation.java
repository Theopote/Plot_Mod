package com.plot.plugin.road.pipeline;

import com.plot.plugin.road.async.RoadPreviewCancellationToken;

/**
 * Phase 2.6.4.2B.4.1 (B41-05): 单条道路边后台生成协作式取消检查点。
 * <p>
 * 仅在当前执行线程通过 {@code try-with-resources} 绑定 {@link RoadPreviewCancellationToken}，
 * 退出时自动恢复先前状态，不改变任何正常生成结果，同步路径无绑定时仅一次 ThreadLocal 判空。
 */
public final class RoadEdgeCancellation {

    private static final ThreadLocal<RoadPreviewCancellationToken> ACTIVE = new ThreadLocal<>();

    private RoadEdgeCancellation() {
    }

    public static Scope activate(RoadPreviewCancellationToken token) {
        RoadPreviewCancellationToken previous = ACTIVE.get();
        if (token != null) {
            ACTIVE.set(token);
        } else {
            ACTIVE.remove();
        }
        return new Scope(previous);
    }

    /** 在耗时循环中调用：若当前线程绑定的请求已取消，立即抛出 {@link java.util.concurrent.CancellationException}。 */
    public static void check() {
        RoadPreviewCancellationToken token = ACTIVE.get();
        if (token != null) {
            token.throwIfCancelled();
        }
    }

    public static boolean isActive() {
        return ACTIVE.get() != null;
    }

    public static final class Scope implements AutoCloseable {
        private final RoadPreviewCancellationToken previous;
        private boolean closed;

        private Scope(RoadPreviewCancellationToken previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (previous != null) {
                ACTIVE.set(previous);
            } else {
                ACTIVE.remove();
            }
        }
    }
}
