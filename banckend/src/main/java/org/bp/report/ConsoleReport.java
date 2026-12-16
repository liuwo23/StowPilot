package org.bp.report;

import org.bp.io.InputData;
import org.bp.model.ContainerSpec;
import org.bp.pack.ContainerEvaluation;
import org.bp.pack.PackingPlan;
import org.bp.pack.PlacedBox;
import org.bp.pack.RemovedCargo;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** 控制台摘要：输入概况、各型号试装结果、选中容器与装填明细。 */
public final class ConsoleReport {

    private static final String TITLE = "== 模式1：单容器装填，最大化容器利用率 ==";

    /**
     * @param removedFile 移出清单路径；未采用移出方案时为 {@code null}
     */
    public void printSuccess(PackingPlan plan, InputData input, Path csvFile, Path removedFile,
                             PrintStream out) {
        out.println(TITLE);
        printInput(input, out);
        out.println();
        out.println("候选容器试装结果：");
        printEvaluations(plan.evaluations(), out);

        ContainerSpec container = plan.container();
        out.println();
        out.printf("选中容器：%s（%d x %d x %d cm，容积 %,d cm³）%n",
                container.code(), container.length(), container.width(), container.height(),
                container.volume());
        out.printf(Locale.ROOT, "利用率：%.2f%%（货物 %,d / 容器 %,d cm³），堆高 %d cm%n",
                plan.utilization() * 100, plan.cargoVolume(), container.volume(), plan.stackHeight());
        out.printf("装填件数：%d/%d，未装入 %d 件%n",
                plan.placedCount(), plan.requestedCount(), plan.missingCount());

        if (plan.partial()) {
            out.printf("部分装填：按「%s」移出 %d 件货物%n",
                    plan.strategy().label(), plan.removed().size());
            printRemoved(plan.removed(), out);
        }

        out.println();
        out.println("装填明细（原点为容器一角，单位 cm）：");
        out.println("   #  Cargo          X    Y    Z      L    W    H");
        int no = 1;
        for (PlacedBox box : plan.placements()) {
            out.printf(Locale.ROOT, "  %2d  %-12s %4d %4d %4d %5d %4d %4d%n",
                    no++, box.cargoCode(), box.x(), box.y(), box.z(),
                    box.length(), box.width(), box.height());
        }

        out.println();
        out.println("结果已写入：" + csvFile.toAbsolutePath());
        if (removedFile != null) {
            out.println("移出清单已写入：" + removedFile.toAbsolutePath());
        }
    }

    public void printFailure(PackingPlan plan, InputData input, List<String> oversizedCargo, PrintStream out) {
        out.println(TITLE);
        printInput(input, out);
        out.println();
        out.println("所有型号连一件货物都放不下，各型号试装结果：");
        printEvaluations(plan.evaluations(), out);
        out.println();

        if (!oversizedCargo.isEmpty()) {
            out.println("超尺寸货物（任何容器都放不下）：" + String.join("、", oversizedCargo));
        }
        out.println("建议：换用更大的容器、改用多容器模式，或拆分/减少货物。");
    }

    private void printRemoved(List<RemovedCargo> removed, PrintStream out) {
        out.println("移出明细：");
        out.println("   #  Cargo          L    W    H         体积(cm³)");
        int no = 1;
        for (RemovedCargo cargo : removed) {
            out.printf(Locale.ROOT, "  %2d  %-12s %4d %4d %4d %14s%n",
                    no++, cargo.cargoCode(), cargo.length(), cargo.width(), cargo.height(),
                    String.format(Locale.ROOT, "%,d", cargo.volume()));
        }
    }

    private void printInput(InputData input, PrintStream out) {
        out.printf("输入：容器 %d 个型号 / 货物 %d 种共 %d 件 / 货物总体积 %,d cm³（尺寸单位 cm）%n",
                input.containers().size(), input.cargo().size(), input.totalPieces(),
                input.cargoVolume());
    }

    private void printEvaluations(List<ContainerEvaluation> evaluations, PrintStream out) {
        out.println("  #  Container    尺寸(cm)                装填     移出  方案       利用率     堆高");
        int no = 1;
        for (ContainerEvaluation evaluation : evaluations) {
            String size = String.format(Locale.ROOT, "%d x %d x %d",
                    evaluation.length(), evaluation.width(), evaluation.height());
            String removed = evaluation.removedCount() == 0 ? "-" : Integer.toString(evaluation.removedCount());
            String strategy = evaluation.strategy() == null ? "-" : evaluation.strategy().label();
            out.printf(Locale.ROOT, "  %2d  %-12s %-22s %3d/%-3d %5s  %-8s %8.2f%% %6d%n",
                    no++, evaluation.containerCode(), size,
                    evaluation.placedCount(), evaluation.requestedCount(),
                    removed, strategy,
                    evaluation.utilization() * 100, evaluation.stackHeight());
        }
    }
}
