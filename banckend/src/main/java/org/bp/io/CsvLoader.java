package org.bp.io;

import org.bp.model.CargoSpec;
import org.bp.model.ContainerSpec;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 读取 case 目录下的 {@code Container.csv} 与 {@code CargoOrder.csv}。
 *
 * <p>尺寸按厘米的整数处理：{@code 60.0} 这类整数值可以接受，{@code 60.5} 会报错。</p>
 */
public final class CsvLoader {

    public static final String CONTAINER_FILE = "Container.csv";
    public static final String CARGO_FILE = "CargoOrder.csv";

    private CsvLoader() {
    }

    /** 从文件系统目录读取。 */
    public static InputData load(Path directory) throws IOException {
        Path containers = directory.resolve(CONTAINER_FILE);
        Path cargo = directory.resolve(CARGO_FILE);
        return new InputData(
                parseContainers(Files.readAllLines(containers, StandardCharsets.UTF_8), containers.toString()),
                parseCargo(Files.readAllLines(cargo, StandardCharsets.UTF_8), cargo.toString()));
    }

    /** 从 classpath 目录读取，例如 {@code loadFromClasspath("case01")}。 */
    public static InputData loadFromClasspath(String directory) throws IOException {
        String base = "/" + directory.replaceAll("^/+", "").replaceAll("/+$", "");
        return new InputData(
                parseContainers(readResource(base + "/" + CONTAINER_FILE), "classpath:" + base + "/" + CONTAINER_FILE),
                parseCargo(readResource(base + "/" + CARGO_FILE), "classpath:" + base + "/" + CARGO_FILE));
    }

    private static List<String> readResource(String path) throws IOException {
        try (InputStream in = CsvLoader.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("classpath 中找不到资源 " + path);
            }
            List<String> lines = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            }
            return lines;
        }
    }

    private static List<ContainerSpec> parseContainers(List<String> lines, String source) {
        List<ContainerSpec> containers = new ArrayList<>();
        for (CsvRow row : table(lines, source, List.of("Code", "Length", "Width", "Height"))) {
            containers.add(new ContainerSpec(
                    requireCode(row, source),
                    requirePositiveInt(row, "Length", source),
                    requirePositiveInt(row, "Width", source),
                    requirePositiveInt(row, "Height", source)));
        }
        if (containers.isEmpty()) {
            throw new IllegalArgumentException(source + " 没有数据行");
        }
        rejectDuplicateCodes(containers.stream().map(ContainerSpec::code).toList(), "容器", source);
        return containers;
    }

    private static List<CargoSpec> parseCargo(List<String> lines, String source) {
        List<CargoSpec> cargo = new ArrayList<>();
        for (CsvRow row : table(lines, source, List.of("Code", "Length", "Width", "Height", "Count"))) {
            cargo.add(new CargoSpec(
                    requireCode(row, source),
                    requirePositiveInt(row, "Length", source),
                    requirePositiveInt(row, "Width", source),
                    requirePositiveInt(row, "Height", source),
                    requirePositiveInt(row, "Count", source)));
        }
        if (cargo.isEmpty()) {
            throw new IllegalArgumentException(source + " 没有数据行");
        }
        rejectDuplicateCodes(cargo.stream().map(CargoSpec::code).toList(), "货物", source);
        return cargo;
    }

    private static void rejectDuplicateCodes(List<String> codes, String kind, String source) {
        Set<String> seen = new LinkedHashSet<>();
        for (String code : codes) {
            if (!seen.add(code)) {
                throw new IllegalArgumentException(source + " 中" + kind + "编码 " + code + " 重复");
            }
        }
    }

    private static String requireCode(CsvRow row, String source) {
        String code = row.values().get("code");
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException(source + " 第 " + row.lineNumber() + " 行 Code 为空");
        }
        return code;
    }

    private static int requirePositiveInt(CsvRow row, String column, String source) {
        String raw = row.values().get(column.toLowerCase(Locale.ROOT));
        String where = source + " 第 " + row.lineNumber() + " 行";
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(where + " " + column + " 为空");
        }
        try {
            int value = new BigDecimal(raw).intValueExact();
            if (value <= 0) {
                throw new IllegalArgumentException(where + " " + column + " 必须为正整数，实际为 " + raw);
            }
            return value;
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException(where + " " + column + " 必须为整数（单位 cm），实际为 " + raw);
        }
    }

    private static List<CsvRow> table(List<String> lines, String source, List<String> requiredColumns) {
        List<CsvRow> rows = new ArrayList<>();
        List<String> header = null;
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (i == 0 && raw.startsWith("\uFEFF")) {
                raw = raw.substring(1);
            }
            if (raw.isBlank()) {
                continue;
            }
            List<String> cells = splitCsvLine(raw, source, i + 1);
            if (header == null) {
                header = cells.stream().map(cell -> cell.trim().toLowerCase(Locale.ROOT)).toList();
                for (String required : requiredColumns) {
                    if (!header.contains(required.toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException(
                                source + " 缺少列 " + required + "，实际表头为 " + cells);
                    }
                }
                continue;
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (int column = 0; column < header.size(); column++) {
                values.put(header.get(column), column < cells.size() ? cells.get(column).trim() : "");
            }
            rows.add(new CsvRow(i + 1, values));
        }
        if (header == null) {
            throw new IllegalArgumentException(source + " 是空文件");
        }
        return rows;
    }

    /** 支持双引号包裹与 {@code ""} 转义的最小 CSV 行解析。 */
    private static List<String> splitCsvLine(String line, String source, int lineNumber) {
        List<String> cells = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    current.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                cells.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        cells.add(current.toString());
        if (quoted) {
            throw new IllegalArgumentException(source + " 第 " + lineNumber + " 行存在未闭合的双引号");
        }
        return cells;
    }

    private record CsvRow(int lineNumber, Map<String, String> values) {
    }
}
