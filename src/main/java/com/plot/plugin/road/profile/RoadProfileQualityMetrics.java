package com.plot.plugin.road.profile;

/**
 * 纵断面质量摘要（预览级，非最终三维土方结算）。
 * <p>
 * Design：连续设计纵断面工程指标；Build：Minecraft 方块化结果；Terrain：中心线挖填估算。
 */
public record RoadProfileQualityMetrics(
        DesignMetrics design,
        BuildMetrics build,
        TerrainMetrics terrain) {

    private static final RoadProfileQualityMetrics EMPTY = new RoadProfileQualityMetrics(
        DesignMetrics.empty(),
        BuildMetrics.empty(),
        TerrainMetrics.empty());

    public record DesignMetrics(
            double maxGradePercent,
            double maxGradeChangePercent,
            double longestGradeRun) {

        private static final DesignMetrics EMPTY = new DesignMetrics(0.0, 0.0, 0.0);

        public static DesignMetrics empty() {
            return EMPTY;
        }

        public boolean exceedsMaxGrade(double limitPercent) {
            return limitPercent > 0.0
                && (!Double.isFinite(maxGradePercent) || maxGradePercent > limitPercent + 1e-6);
        }

        public boolean exceedsMaxGradeChange(double limitPercent) {
            return limitPercent > 0.0
                && (!Double.isFinite(maxGradeChangePercent) || maxGradeChangePercent > limitPercent + 1e-6);
        }

        public boolean hasInvalidData() {
            return !Double.isFinite(maxGradePercent) || !Double.isFinite(maxGradeChangePercent);
        }
    }

    public record BuildMetrics(
            int stepCount,
            int longestFlatRun,
            double maxDesignBuildDeviation,
            int abnormalStepCount,
            double cumulativeGradeError) {

        private static final BuildMetrics EMPTY =
            new BuildMetrics(0, 0, 0.0, 0, 0.0);

        public static BuildMetrics empty() {
            return EMPTY;
        }

        public boolean hasAbnormalSteps() {
            return abnormalStepCount > 0;
        }

        public boolean hasDesignBuildMismatch() {
            return maxDesignBuildDeviation > 1.0;
        }
    }

    public record TerrainMetrics(
            double cutBlockColumns,
            double fillBlockColumns,
            int loadedSampleCount,
            int totalSampleCount) {

        public TerrainMetrics(double cutBlockColumns, double fillBlockColumns) {
            this(cutBlockColumns, fillBlockColumns, 0, 0);
        }

        private static final TerrainMetrics EMPTY = new TerrainMetrics(0.0, 0.0, 0, 0);

        public static TerrainMetrics empty() {
            return EMPTY;
        }

        public double earthworkBlockColumns() {
            return cutBlockColumns + fillBlockColumns;
        }

        /** 填方减挖方；正数表示净填。 */
        public double balanceBlockColumns() {
            return fillBlockColumns - cutBlockColumns;
        }

        /** V-07: 已加载地形样本覆盖率 [0, 1]；无样本时返回 1.0。 */
        public double terrainCoverageRatio() {
            return totalSampleCount > 0 ? (double) loadedSampleCount / totalSampleCount : 1.0;
        }

        public boolean hasUnloadedTerrain() {
            return totalSampleCount > 0 && loadedSampleCount < totalSampleCount;
        }
    }

    public static RoadProfileQualityMetrics empty() {
        return EMPTY;
    }

    public boolean isEmpty() {
        return this == EMPTY;
    }
}
