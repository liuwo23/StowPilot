package org.bp.io;

import org.bp.model.CargoSpec;
import org.bp.model.ContainerSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CsvLoaderTest {

    @Test
    void loadsCase01FromClasspath() throws IOException {
        InputData input = CsvLoader.loadFromClasspath("case01");

        assertEquals(3, input.containers().size());
        ContainerSpec cc1 = input.containers().get(0);
        assertEquals("CC1", cc1.code());
        assertEquals(606, cc1.length());
        assertEquals(244, cc1.width());
        assertEquals(259, cc1.height());
        assertEquals(38_296_776L, cc1.volume());

        assertEquals(5, input.cargo().size());
        CargoSpec co5 = input.cargo().get(4);
        assertEquals("CO5", co5.code());
        assertEquals(150, co5.length());
        assertEquals(100, co5.width());
        assertEquals(120, co5.height());
        assertEquals(18, co5.count());

        assertEquals(98, input.totalPieces());
        assertEquals(62_502_500L, input.cargoVolume());
    }

    @Test
    void acceptsWholeNumberWrittenAsDecimal(@TempDir Path dir) throws IOException {
        writeCase(dir, "CC1,606.0,244,259\n", "CO1,60,40,40,2\n");

        InputData input = CsvLoader.load(dir);

        assertEquals(606, input.containers().get(0).length());
    }

    @Test
    void rejectsFractionalSize(@TempDir Path dir) throws IOException {
        writeCase(dir, "CC1,60.5,244,259\n", "CO1,60,40,40,2\n");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> CsvLoader.load(dir));

        assertTrue(error.getMessage().contains("60.5"), error.getMessage());
    }

    @Test
    void rejectsDuplicateCargoCode(@TempDir Path dir) throws IOException {
        writeCase(dir, "CC1,606,244,259\n", "CO1,60,40,40,1\nCO1,55,45,35,2\n");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> CsvLoader.load(dir));

        assertTrue(error.getMessage().contains("CO1"), error.getMessage());
    }

    @Test
    void rejectsMissingColumn(@TempDir Path dir) throws IOException {
        writeCase(dir, "CC1,606,244,259\n", "CO1,60,40,40\n");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> CsvLoader.load(dir));

        assertTrue(error.getMessage().contains("Count"), error.getMessage());
    }

    private static void writeCase(Path dir, String containers, String cargo) throws IOException {
        Files.writeString(dir.resolve(CsvLoader.CONTAINER_FILE),
                "Code,Length,Width,Height\n" + containers, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(CsvLoader.CARGO_FILE),
                "Code,Length,Width,Height,Count\n" + cargo, StandardCharsets.UTF_8);
    }
}
