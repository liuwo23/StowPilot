package org.bp.pack;

import org.bp.model.ContainerSpec;

import java.util.List;

/**
 * 模式1 的装填方案：至多一个容器。
 *
 * <p>当 {@code container == null} 时表示连一件货物都放不下，{@code placements} 为空，
 * {@code evaluations} 记录各型号的试装情况。</p>
 *
 * <p>当 {@code complete == false} 但 {@code container != null} 时，表示部分装填：
 * 已按某种移出方案移出 {@code removed} 中的货物。</p>
 *
 * @param complete        是否装下了全部货物
 * @param container       选中的容器型号；失败时为 {@code null}
 * @param utilization     体积利用率（0~1），按已装入货物计算
 * @param cargoVolume     已装入货物总体积，单位 cm³
 * @param containerVolume 容器容积，单位 cm³
 * @param requestedCount  货物总件数
 * @param placedCount     实际装入件数
 * @param stackHeight     堆高，单位 cm
 * @param placements      每件已装货物的位置与姿态
 * @param removed         被移出的货物；全部装下时为空
 * @param strategy        移出方案；全部装下时为 {@code null}
 * @param evaluations     每个容器型号的试装结果
 */
public record PackingPlan(
        boolean complete,
        ContainerSpec container,
        double utilization,
        long cargoVolume,
        long containerVolume,
        int requestedCount,
        int placedCount,
        int stackHeight,
        List<PlacedBox> placements,
        List<RemovedCargo> removed,
        RemovalStrategy strategy,
        List<ContainerEvaluation> evaluations) {

    public PackingPlan {
        placements = List.copyOf(placements);
        removed = List.copyOf(removed);
        evaluations = List.copyOf(evaluations);
    }

    public int missingCount() {
        return requestedCount - placedCount;
    }

    /** 是否采用了移出方案（部分装填）。 */
    public boolean partial() {
        return container != null && !complete;
    }
}
