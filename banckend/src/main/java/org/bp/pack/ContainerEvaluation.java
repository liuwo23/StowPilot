package org.bp.pack;

/**
 * 单个容器型号的试装结果。
 *
 * @param containerCode   容器编码
 * @param length          容器长
 * @param width           容器宽
 * @param height          容器高
 * @param complete        是否装下了全部货物
 * @param placedCount     实际装入件数
 * @param requestedCount  货物总件数
 * @param utilization     体积利用率（0~1），按已装入货物计算
 * @param stackHeight     堆高，单位 cm
 * @param containerVolume 容器容积，单位 cm³
 * @param removedCount    该型号采用的移出方案移出的件数；全部装下时为 0
 * @param strategy         该型号采用的移出方案；全部装下或完全放不下时为 {@code null}
 */
public record ContainerEvaluation(
        String containerCode,
        int length,
        int width,
        int height,
        boolean complete,
        int placedCount,
        int requestedCount,
        double utilization,
        int stackHeight,
        long containerVolume,
        int removedCount,
        RemovalStrategy strategy) {

    public int missingCount() {
        return requestedCount - placedCount;
    }
}
