package org.bp.report;

import org.bp.pack.PackingPlan;
import org.bp.pack.PlacedBox;
import org.bp.pack.RemovalStrategy;
import org.bp.pack.RemovedCargo;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 把装填结果写成 CSV：一行一件货物，容器信息重复在每一行，便于用 Excel 直接查看。
 *
 * <p>若采用了移出方案，另有 {@code packing-removed.csv} 记录被移出的货物。</p>
 */
public final class CsvReportWriter {

    public static final String HEADER =
            "No,ContainerCode,ContainerLength,ContainerWidth,ContainerHeight,"
                    + "UtilizationPercent,CargoCode,X,Y,Z,Length,Width,Height";

    /** 移出清单的表头：移出时保留货物的原始姿态与体积。 */
    public static final String REMOVED_HEADER = "No,CargoCode,Length,Width,Height,Volume,Strategy";

    /** 移出清单的默认文件名，与主结果放在同一目录。 */
    public static final String REMOVED_FILE_NAME = "packing-removed.csv";

    public void write(PackingPlan plan, Path output) throws IOException {
        Path absolute = output.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        String percentage = String.format(Locale.ROOT, "%.2f", plan.utilization() * 100);
        var container = plan.container();

        try (BufferedWriter writer = Files.newBufferedWriter(absolute, StandardCharsets.UTF_8)) {
            writer.write(HEADER);
            writer.newLine();
            int no = 1;
            for (PlacedBox box : plan.placements()) {
                String line = String.join(",",
                        Integer.toString(no++),
                        escape(container.code()),
                        Integer.toString(container.length()),
                        Integer.toString(container.width()),
                        Integer.toString(container.height()),
                        percentage,
                        escape(box.cargoCode()),
                        Integer.toString(box.x()),
                        Integer.toString(box.y()),
                        Integer.toString(box.z()),
                        Integer.toString(box.length()),
                        Integer.toString(box.width()),
                        Integer.toString(box.height()));
                writer.write(line);
                writer.newLine();
            }
        }
    }

    /**
     * 写出被移出的货物清单。
     *
     * @param removed  被移出的货物；为空时不创建文件
     * @param strategy 采用的移出方案
     */
    public void writeRemoved(List<RemovedCargo> removed, RemovalStrategy strategy, Path output)
            throws IOException {
        if (removed == null || removed.isEmpty()) {
            return;
        }
        Path absolute = output.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        String strategyName = strategy == null ? "" : strategy.name();
        try (BufferedWriter writer = Files.newBufferedWriter(absolute, StandardCharsets.UTF_8)) {
            writer.write(REMOVED_HEADER);
            writer.newLine();
            int no = 1;
            for (RemovedCargo cargo : removed) {
                String line = String.join(",",
                        Integer.toString(no++),
                        escape(cargo.cargoCode()),
                        Integer.toString(cargo.length()),
                        Integer.toString(cargo.width()),
                        Integer.toString(cargo.height()),
                        Long.toString(cargo.volume()),
                        strategyName);
                writer.write(line);
                writer.newLine();
            }
        }
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return '"' + value.replace("\"", "\"\"") + '"';
        }
        return value;
    }
}
