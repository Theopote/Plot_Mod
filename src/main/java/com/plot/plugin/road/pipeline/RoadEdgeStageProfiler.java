package com.plot.plugin.road.pipeline;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 单边生成内部细粒度耗时探针（Phase 2.6.2.1 / PFB01）。
 * <p>
 * 默认关闭（{@code enabled == false}），生产路径仅做一次 volatile 读取，不改变任何生成行为。
 */
public final class RoadEdgeStageProfiler {

    public record StageStat(String stage, long calls, long totalNanos, long maxNanos) {
        public double totalMs() {
            return totalNanos / 1_000_000.0;
        }

        public double maxMs() {
            return maxNanos / 1_000_000.0;
        }

        public double avgMs() {
            return calls > 0 ? (totalNanos / 1_000_000.0) / calls : 0.0;
        }

        public String summary() {
            return String.format(Locale.ROOT,
                "%s(calls=%d total=%.2fms avg=%.3fms max=%.2fms)",
                stage, calls, totalMs(), avgMs(), maxMs());
        }
    }

    private static final class MutableStat {
        long calls;
        long totalNanos;
        long maxNanos;
    }

    private static volatile boolean enabled = false;
    private static final Map<String, MutableStat> STATS = new LinkedHashMap<>();

    private RoadEdgeStageProfiler() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static synchronized void reset(boolean enable) {
        STATS.clear();
        enabled = enable;
    }

    public static long start() {
        return enabled ? System.nanoTime() : 0L;
    }

    public static long record(String stage, long startedNanos) {
        if (!enabled) {
            return 0L;
        }
        long now = System.nanoTime();
        long elapsed = Math.max(0L, now - startedNanos);
        synchronized (STATS) {
            MutableStat stat = STATS.computeIfAbsent(stage, ignored -> new MutableStat());
            stat.calls++;
            stat.totalNanos += elapsed;
            if (elapsed > stat.maxNanos) {
                stat.maxNanos = elapsed;
            }
        }
        return now;
    }

    public static synchronized Map<String, StageStat> snapshot() {
        Map<String, StageStat> copy = new LinkedHashMap<>();
        for (var entry : STATS.entrySet()) {
            MutableStat s = entry.getValue();
            copy.put(entry.getKey(), new StageStat(entry.getKey(), s.calls, s.totalNanos, s.maxNanos));
        }
        return copy;
    }
}
