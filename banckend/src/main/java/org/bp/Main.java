package org.bp;

import org.bp.io.CsvLoader;
import org.bp.io.InputData;
import org.bp.pack.Mode1Packer;
import org.bp.pack.PackingPlan;
import org.bp.report.ConsoleReport;
import org.bp.report.CsvReportWriter;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 程序入口。
 *
 * <p>默认读取 classpath 中的 {@code case01}（即 {@code src/main/resources/case01}），
 * 按模式1 装填，并把结果写到 {@code target/packing-result.csv}；
 * 若装不下而采用了移出方案，再写一份 {@code target/packing-removed.csv}。</p>
 *
 * <p>退出码：0 = 已产出装填方案（可能含移出）；1 = 输入/读写错误；
 * 2 = 所有型号连一件货物都放不下。</p>
 */
public final class Main {

    private static final String DEFAULT_CASE = "case01";
    private static final Path DEFAULT_OUTPUT = Path.of("target", "packing-result.csv");

    private Main() {
    }

    public static void main(String[] args) {
        int exitCode;
        try {
            exitCode = run(args);
        } catch (IllegalArgumentException e) {
            System.err.println("输入错误：" + e.getMessage());
            exitCode = 1;
        } catch (IOException e) {
            System.err.println("读写失败：" + e.getMessage());
            exitCode = 1;
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] args) throws IOException {
        Options options = Options.parse(args);
        if (options.help()) {
            printUsage();
            return 0;
        }

        InputData input = options.inputDirectory() != null
                ? CsvLoader.load(options.inputDirectory())
                : CsvLoader.loadFromClasspath(options.caseName());

        Mode1Packer packer = new Mode1Packer();
        PackingPlan plan = packer.pack(input);
        ConsoleReport console = new ConsoleReport();

        if (plan.container() == null) {
            console.printFailure(plan, input, packer.oversizedCargo(input), System.out);
            return 2;
        }

        Path output = options.outputFile();
        Path removedFile = plan.removed().isEmpty()
                ? null
                : output.toAbsolutePath().resolveSibling(CsvReportWriter.REMOVED_FILE_NAME);

        CsvReportWriter writer = new CsvReportWriter();
        writer.write(plan, output);
        if (removedFile != null) {
            writer.writeRemoved(plan.removed(), plan.strategy(), removedFile);
        }
        console.printSuccess(plan, input, output, removedFile, System.out);
        return 0;
    }

    private static void printUsage() {
        System.out.println("""
                用法: 3dbinpacking [选项]
                      java -jar 3dbinpacking.jar [选项]

                选项:
                  --input <目录>   Container.csv 与 CargoOrder.csv 所在目录
                  --case <名称>    classpath 下的用例目录名，默认 case01
                  --output <文件>  结果 CSV 路径，默认 target/packing-result.csv
                  --help, -h       显示本帮助

                模式1：只使用 1 个容器。
                  1. 优先装下全部货物，并选利用率最高的型号；
                  2. 装不下时分别尝试「大件优先」「小件优先」两种移出方案，
                     每种方案依次移出 1、2、… 件，第一次装得下即停，
                     取利用率更高的方案；
                  3. 跨型号按「装入件数多 → 利用率高」评优。

                有移出时额外写出 packing-removed.csv（与结果文件同目录）。
                退出码：0 = 已产出装填方案（可能含移出）；2 = 一件都放不下。
                """);
    }

    private record Options(Path inputDirectory, Path outputFile, String caseName, boolean help) {

        static Options parse(String[] args) {
            Path inputDirectory = null;
            Path outputFile = DEFAULT_OUTPUT;
            String caseName = DEFAULT_CASE;
            boolean help = false;

            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--input" -> inputDirectory = Path.of(requireValue(args, ++i, "--input"));
                    case "--output" -> outputFile = Path.of(requireValue(args, ++i, "--output"));
                    case "--case" -> caseName = requireValue(args, ++i, "--case");
                    case "--help", "-h" -> help = true;
                    default -> throw new IllegalArgumentException(
                            "未知参数 " + args[i] + "，用 --help 查看用法");
                }
            }
            return new Options(inputDirectory, outputFile, caseName, help);
        }

        private static String requireValue(String[] args, int index, String option) {
            if (index >= args.length) {
                throw new IllegalArgumentException(option + " 缺少参数值");
            }
            return args[index];
        }
    }
}
