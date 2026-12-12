package com.gtnewhorizons.retrofuturagradle.mcp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UncachedClassLoaderTest {

    @Test
    void closingALoaderKeepsOthersReadableAndReleasesTheJar(@TempDir Path dir) throws IOException {
        final Path jar = dir.resolve("library.jar");
        final byte[] content = "content".getBytes(StandardCharsets.UTF_8);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("rfg-test/resource.txt"));
            out.write(content);
        }

        final URL[] urls = { jar.toUri().toURL() };
        try (URLClassLoader first = new UncachedClassLoader(urls);
                URLClassLoader second = new UncachedClassLoader(urls)) {
            assertNull(first.getResourceAsStream("rfg-test/missing.txt"));
            try (InputStream held = second.getResourceAsStream("rfg-test/resource.txt")) {
                first.getResourceAsStream("rfg-test/resource.txt").close();
                first.close();
                assertArrayEquals(content, held.readAllBytes());
            }
        }
        // Fails on Windows if a loader still holds the jar
        Files.delete(jar);
    }
}
