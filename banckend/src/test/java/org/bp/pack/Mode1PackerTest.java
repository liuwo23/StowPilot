package org.bp.pack;

import org.bp.io.CsvLoader;
import org.bp.io.InputData;
import org.bp.model.CargoSpec;
import org.bp.model.ContainerSpec;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Mode1PackerTest {

    private final Mode1Packer packer = new Mode1Packer();

    @Test
    void selectsTheContainerThatTakesTheMostPieces() throws IOException {
        InputData input = CsvLoader.loadFromClasspath("case01");

        PackingPlan plan = packer.pack(input);

        assertFalse(plan.complete(), "98 件货物单个容器装不下，需要移出部分货物");
        assertTrue(plan.partial());
        assertNotNull(plan.container());
        assertEquals("CC2", plan.container().code());
        assertEquals(96, plan.placedCount());
        assertEquals(2, plan.missingCount());
        assertEquals(RemovalStrategy.LARGEST_FIRST, plan.strategy());
        assertEquals(2, plan.removed().size());
        assertEquals(58_902_500.0 / 77_035_924.0, plan.utilization(), 1e-9);
    }

    @Test
    void evaluatesEveryContainerType() throws IOException {
        InputData input = CsvLoader.loadFromClasspath("case01");

        PackingPlan plan = packer.pack(input);

        assertEquals(List.of("CC1", "CC2", "CC3"),
                plan.evaluations().stream().map(ContainerEvaluation::containerCode).toList());
    }

    @Test
    void everyPlacementStaysInsideTheSelectedContainer() throws IOException {
        InputData input = CsvLoader.loadFromClasspath("case01");
        PackingPlan plan = packer.pack(input);
        ContainerSpec container = plan.container();

        assertEquals(plan.placedCount(), plan.placements().size());
        for (PlacedBox box : plan.placements()) {
            assertTrue(box.x() >= 0 && box.y() >= 0 && box.z() >= 0, "坐标不能为负：" + box);
            assertTrue(box.endX() <= container.length(), "超出容器长：" + box);
            assertTrue(box.endY() <= container.width(), "超出容器宽：" + box);
            assertTrue(box.endZ() <= container.height(), "超出容器高：" + box);
        }
    }

    @Test
    void everyPlacementHasTheOrientationOfItsCargo() throws IOException {
        InputData input = CsvLoader.loadFromClasspath("case01");
        PackingPlan plan = packer.pack(input);

        for (PlacedBox box : plan.placements()) {
            CargoSpec cargo = byCode(input.cargo(), box.cargoCode());
            List<Integer> expected = new ArrayList<>(
                    List.of(cargo.length(), cargo.width(), cargo.height()));
            List<Integer> actual = List.of(box.length(), box.width(), box.height());
            expected.sort(Integer::compareTo);
            List<Integer> sortedActual = new ArrayList<>(actual);
            sortedActual.sort(Integer::compareTo);
            assertEquals(expected, sortedActual, "货物 " + cargo.code() + " 姿态不合法");
        }
    }

    @Test
    void removesTheSmallestFirstWhenThatLeavesMoreVolumePacked() {
        InputData input = new InputData(
                List.of(new ContainerSpec("BOX", 100, 100, 100)),
                List.of(new CargoSpec("BIG", 90, 90, 90, 1),
                        new CargoSpec("SMALL", 60, 60, 60, 2)));

        PackingPlan plan = packer.pack(input);

        assertFalse(plan.complete(), "全量装不下");
        assertTrue(plan.partial());
        assertEquals(RemovalStrategy.SMALLEST_FIRST, plan.strategy());
        assertEquals(1, plan.placedCount());
        assertEquals("BIG", plan.placements().get(0).cargoCode());
        assertEquals(2, plan.removed().size());
        assertEquals(729_000.0 / 1_000_000.0, plan.utilization(), 1e-9);
    }

    @Test
    void removesTheLargestFirstWhenThatStillFitsMorePieces() {
        InputData input = new InputData(
                List.of(new ContainerSpec("BOX", 100, 100, 100)),
                List.of(new CargoSpec("BIG", 90, 90, 90, 2),
                        new CargoSpec("SMALL", 10, 10, 10, 1)));

        PackingPlan plan = packer.pack(input);

        assertFalse(plan.complete(), "两件 BIG 装不进 100 cm");
        assertEquals(RemovalStrategy.LARGEST_FIRST, plan.strategy());
        assertEquals(2, plan.placedCount());
        assertEquals(1, plan.removed().size());
        assertEquals("BIG", plan.removed().get(0).cargoCode());
    }

    @Test
    void prefersTheContainerTakingMorePiecesOverHigherUtilization() {
        InputData input = new InputData(
                List.of(new ContainerSpec("TIGHT", 100, 100, 100),
                        new ContainerSpec("ROOMY", 200, 200, 200)),
                List.of(new CargoSpec("A", 90, 90, 90, 2)));

        PackingPlan plan = packer.pack(input);

        assertTrue(plan.complete());
        assertEquals("ROOMY", plan.container().code(), "件数优先于利用率");
        assertEquals(2, plan.placedCount());
    }

    @Test
    void failsWhenNothingFitsAtAll() {
        InputData input = new InputData(
                List.of(new ContainerSpec("BOX", 50, 50, 50)),
                List.of(new CargoSpec("HUGE", 60, 60, 60, 1)));

        PackingPlan plan = packer.pack(input);

        assertFalse(plan.complete());
        assertNull(plan.container());
        assertEquals(0, plan.placedCount());
        assertTrue(plan.removed().isEmpty());
        assertEquals(List.of("HUGE"), packer.oversizedCargo(input));
    }

    private static CargoSpec byCode(List<CargoSpec> cargo, String code) {
        return cargo.stream()
                .filter(spec -> spec.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未知货物编码 " + code));
    }
}
