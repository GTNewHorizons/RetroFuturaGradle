package com.gtnewhorizons.retrofuturagradle.fgpatchers;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReobfExceptorTest {

    @Test
    void readingTheMappingsReleasesTheirFiles(@TempDir Path dir) throws IOException {
        final ReobfExceptor exc = new ReobfExceptor();
        exc.deobfJar = emptyJar(dir.resolve("deobf.jar"));
        exc.toReobfJar = emptyJar(dir.resolve("recomp.jar"));
        exc.fieldCSV = write(dir.resolve("fields.csv"), "searge,name,side,desc\nfield_1_a,first,0,\n");
        exc.methodCSV = write(dir.resolve("methods.csv"), "searge,name,side,desc\nfunc_1_a,run,0,\n");
        exc.excConfig = write(dir.resolve("srg.exc"), "a/B=CL_00001_\n");

        exc.doFirstThings();

        // Fails on Windows while a file is still open
        for (final Path file : new Path[] { exc.fieldCSV.toPath(), exc.methodCSV.toPath(), exc.excConfig.toPath() }) {
            assertDoesNotThrow(() -> Files.delete(file), file.getFileName().toString());
        }
    }

    private static java.io.File emptyJar(Path path) throws IOException {
        new JarOutputStream(Files.newOutputStream(path)).close();
        return path.toFile();
    }

    private static java.io.File write(Path path, String content) throws IOException {
        return Files.writeString(path, content).toFile();
    }
}
