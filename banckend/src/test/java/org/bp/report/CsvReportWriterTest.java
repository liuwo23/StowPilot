package org.bp.report;

import org.bp.io.CsvLoader;
import org.bp.io.InputData;
import org.bp.pack.Mode1Packer;
import org.bp.pack.PackingPlan;
import org.bp.pack.RemovalStrategy;
import org.bp.pack.RemovedCargo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CsvReportWriterTest {

    @Test
    void writesOneRowPerPlacedBoxAndCreatesParentDirectories(@TempDir Path dir) throws IOException {
        InputData input = CsvLoader.loadFromClasspath("case01");
        PackingPlan plan = new Mode1Packer().pack(input);
        Path output = dir.resolve("nested").resolve("packing-result.csv");

        new CsvReportWriter().write(plan, output);

        assertTrue(Files.exists(output), "应当自动创建输出目录");
        List<String> lines = Files.readAllLines(output, StandardCharsets.UTF_8);
        assertEquals(1 + plan.placements().size(), lines.size());
        assertEquals(CsvReportWriter.HEADER, lines.get(0));

        String[] first = lines.get(1).split(",");
        assertEquals("1", first[0]);
        assertEquals("CC2", first[1]);
        assertEquals("1219", first[2]);
        assertEquals("244", first[3]);
        assertEquals("259", first[4]);
        assertEquals("76.46", first[5]);
        assertEquals(plan.placements().get(0).cargoCode(), first[6]);
        assertEquals(Integer.parseInt(first[10]), plan.placements().get(0).length());
    }

    @Test
    void writesRemovedCargoWithTheChosenStrategy(@TempDir Path dir) throws IOException {
        Path output = dir.resolve("packing-removed.csv");

        new CsvReportWriter().writeRemoved(
                List.of(new RemovedCargo("CO5", 150, 120, 100)),
                RemovalStrategy.SMALLEST_FIRST,
                output);

        List<String> lines = Files.readAllLines(output, StandardCharsets.UTF_8);
        assertEquals(CsvReportWriter.REMOVED_HEADER, lines.get(0));
        assertEquals(2, lines.size());
        assertEquals("1,CO5,150,120,100,1800000,SMALLEST_FIRST", lines.get(1));
    }

    @Test
    void doesNotCreateRemovedFileWhenNothingWasRemoved(@TempDir Path dir) throws IOException {
        Path output = dir.resolve("packing-removed.csv");

        new CsvReportWriter().writeRemoved(List.of(), RemovalStrategy.LARGEST_FIRST, output);

        assertTrue(!Files.exists(output), "没有移出时不应创建文件");
    }
}
