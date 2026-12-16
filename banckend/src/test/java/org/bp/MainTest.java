package org.bp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainTest {

    @Test
    void packsCase01AndReturnsZero(@TempDir Path dir) throws IOException {
        Path output = dir.resolve("result.csv");

        int exitCode = Main.run(new String[]{"--output", output.toString()});

        assertEquals(0, exitCode);
        assertTrue(Files.exists(output));
        String content = Files.readString(output, StandardCharsets.UTF_8);
        assertTrue(content.startsWith("No,ContainerCode"), content);
        assertEquals(97, content.lines().count(), "1 行表头 + 96 件已装货物");

        Path removed = dir.resolve("packing-removed.csv");
        assertTrue(Files.exists(removed), "有移出时应写出移出清单");
        assertEquals(3, Files.readAllLines(removed, StandardCharsets.UTF_8).size(), "1 行表头 + 2 件移出货物");
    }

    @Test
    void rejectsUnknownOption() {
        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> Main.run(new String[]{"--nope"}));
        assertTrue(error.getMessage().contains("--nope"), error.getMessage());
    }
}
