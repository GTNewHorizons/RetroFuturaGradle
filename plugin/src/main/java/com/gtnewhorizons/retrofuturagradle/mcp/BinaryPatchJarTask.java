package com.gtnewhorizons.retrofuturagradle.mcp;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;
import java.util.zip.Adler32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.inject.Inject;

import org.apache.commons.collections4.iterators.EnumerationIterator;
import org.apache.commons.collections4.iterators.IteratorIterable;
import org.apache.commons.compress.java.util.jar.Pack200;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ArchiveOperations;
import org.gradle.api.file.ConfigurableFileTree;
import org.gradle.api.file.FileTree;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import com.google.common.collect.ImmutableMap;
import com.gtnewhorizons.retrofuturagradle.fg12shadow.com.nothome.delta.GDiffPatcher;
import com.gtnewhorizons.retrofuturagradle.util.HashUtils;
import com.gtnewhorizons.retrofuturagradle.util.IJarTransformTask;
import com.gtnewhorizons.retrofuturagradle.util.MessageDigestConsumer;

import lzma.sdk.lzma.Decoder;
import lzma.streams.LzmaInputStream;

/**
 * Applies one side's binary patches from a Forge universal jar to that side's vanilla jar, as Forge does at runtime.
 * The patches carry checksums of the unmodified vanilla classes, so they must be applied before the sides are merged.
 */
@CacheableTask
public abstract class BinaryPatchJarTask extends DefaultTask implements IJarTransformTask {

    /** The jar containing {@code binpatches.pack.lzma}, i.e. the Forge universal jar. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getPatchesJar();

    /** The patch set to apply: {@code client} or {@code server}. */
    @Input
    public abstract Property<String> getSide();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getExtraClassesJar();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileTree getExtraResourcesTree();

    @Inject
    protected abstract ArchiveOperations getArchiveOperations();

    @Override
    public MessageDigestConsumer hashInputs() {
        return HashUtils.addPropertyToHash(getPatchesJar()).andThen(HashUtils.addPropertyToHash(getSide()))
                .andThen(HashUtils.addPropertyToHash(getExtraClassesJar()))
                .andThen(HashUtils.addPropertyToHash(getExtraResourcesTree()));
    }

    @TaskAction
    public void patchJar() throws IOException {
        final Map<String, ClassPatch> patches = loadPatches(getPatchesJar().get().getAsFile(), getSide().get());
        final GDiffPatcher patcher = new GDiffPatcher();

        final File inputJar = getInputJar().get().getAsFile();
        final File extraClassesJar = getExtraClassesJar().get().getAsFile();
        final File outputJar = getOutputJar().get().getAsFile();
        FileUtils.deleteQuietly(outputJar);

        final Set<String> processed = new HashSet<>();

        final Adler32 hasher = new Adler32();
        try (final ZipFile inZip = new ZipFile(inputJar);
                final FileOutputStream fos = FileUtils.openOutputStream(outputJar);
                final BufferedOutputStream bos = new BufferedOutputStream(fos);
                final ZipOutputStream out = new ZipOutputStream(bos)) {
            // Apply patches
            for (ZipEntry e : new IteratorIterable<>(new EnumerationIterator<>(inZip.entries()))) {
                if (e.getName().contains("META-INF")) {
                    continue;
                }
                if (e.isDirectory()) {
                    out.putNextEntry(e);
                } else {
                    final ZipEntry newEntry = new ZipEntry(e.getName());
                    e.setTime(newEntry.getTime());
                    out.putNextEntry(newEntry);

                    byte[] data = IOUtils.toByteArray(inZip.getInputStream(e));
                    ClassPatch patch = patches.get(e.getName().replace('\\', '/'));

                    if (patch != null) {
                        hasher.reset();
                        hasher.update(data, 0, data.length);
                        final int hash = (int) hasher.getValue();
                        if (hash != patch.inputChecksum) {
                            throw new RuntimeException(
                                    String.format(
                                            "Mismatched checksum for class %s: expected %d, got %d",
                                            e.getName(),
                                            patch.inputChecksum,
                                            hash));
                        }
                        data = patcher.patch(data, patch.patch);
                    }
                    out.write(data);
                    out.closeEntry();
                }
                processed.add(e.getName());
            }
            // Classes added by patches that don't exist in vanilla
            for (Map.Entry<String, ClassPatch> entry : patches.entrySet()) {
                final String name = entry.getKey();
                final ClassPatch patch = entry.getValue();
                if (processed.contains(name)) {
                    continue;
                }
                if (patch.existsAtTarget) {
                    throw new RuntimeException(
                            String.format("Patch %s targets class %s, which isn't in the input jar", patch.name, name));
                }
                out.putNextEntry(new ZipEntry(name));
                out.write(patcher.patch(new byte[0], patch.patch));
                out.closeEntry();
                processed.add(name);
            }
            // Copy extra classes
            {
                final FileTree tree = getArchiveOperations().zipTree(getExtraClassesJar().getAsFile().get());
                tree.visit(fvd -> {
                    if (fvd.isDirectory()) {
                        return;
                    }
                    final String name = fvd.getRelativePath().toString().replace('\\', '/');
                    if (!name.endsWith(".class") || processed.contains(name)) {
                        return;
                    }
                    ZipEntry newEntry = new ZipEntry(name);
                    newEntry.setTime(fvd.getLastModified());
                    try {
                        out.putNextEntry(newEntry);
                        out.write(IOUtils.toByteArray(fvd.open()));
                        out.closeEntry();
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                    processed.add(name);
                });
            }
            // Copy resources
            getExtraResourcesTree().visit(fvd -> {
                if (fvd.isDirectory()) {
                    return;
                }
                try {
                    final String name = fvd.getRelativePath().toString().replace('\\', '/');
                    if (!processed.contains(name)) {
                        final ZipEntry newEntry = new ZipEntry(name);
                        newEntry.setTime(fvd.getLastModified());
                        out.putNextEntry(newEntry);
                        IOUtils.copy(fvd.open(), out);
                        processed.add(name);
                        out.closeEntry();
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            out.flush();
            bos.flush();
        }
    }

    private static Map<String, ClassPatch> loadPatches(File patchesJar, String side) throws IOException {
        final byte[] patchesJarBytes;
        final byte[] decompressedPatchesLzma;
        try (ZipFile patchesZip = new ZipFile(patchesJar)) {
            final ZipEntry lzmaEntry = patchesZip.getEntry("binpatches.pack.lzma");
            if (lzmaEntry == null) {
                throw new IOException("No binpatches.pack.lzma in " + patchesJar);
            }
            try (LzmaInputStream decompressed = new LzmaInputStream(
                    patchesZip.getInputStream(lzmaEntry),
                    new Decoder())) {
                decompressedPatchesLzma = IOUtils.toByteArray(decompressed);
            }
        }
        try (ByteArrayInputStream decompressed = new ByteArrayInputStream(decompressedPatchesLzma);
                ByteArrayOutputStream jarBytes = new ByteArrayOutputStream();
                JarOutputStream jarOut = new JarOutputStream(jarBytes);) {
            Pack200.newUnpacker().unpack(decompressed, jarOut);
            jarOut.finish();
            patchesJarBytes = jarBytes.toByteArray();
        }

        final Pattern patchNamePattern = Pattern.compile("binpatch/" + Pattern.quote(side) + "/.*\\.binpatch");
        final ImmutableMap.Builder<String, ClassPatch> mapBuilder = new ImmutableMap.Builder<>();
        try (JarInputStream jis = new JarInputStream(new ByteArrayInputStream(patchesJarBytes))) {
            JarEntry entry;
            while ((entry = jis.getNextJarEntry()) != null) {
                if (patchNamePattern.matcher(entry.getName()).matches()) {
                    final byte[] patchBytes = IOUtils.toByteArray(jis);
                    final ClassPatch patch = readPatch(entry, patchBytes);
                    final String patchedFile = patch.sourceClassName.replace('.', '/') + ".class";
                    mapBuilder.put(patchedFile, patch);
                } else {
                    jis.closeEntry();
                }
            }
        }
        return mapBuilder.buildOrThrow();
    }

    private static ClassPatch readPatch(JarEntry entry, byte[] rawPatchBytes) throws IOException {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(rawPatchBytes))) {
            final String name = input.readUTF();
            final String sourceClassName = input.readUTF();
            final String targetClassName = input.readUTF();
            final boolean checksumExists = input.readBoolean();
            final int inputChecksum;
            if (checksumExists) {
                inputChecksum = input.readInt();
            } else {
                inputChecksum = 0;
            }
            final int patchLength = input.readInt();
            final byte[] patchBytes = new byte[patchLength];
            input.readFully(patchBytes);

            return new ClassPatch(name, sourceClassName, targetClassName, checksumExists, inputChecksum, patchBytes);
        }
    }

    private record ClassPatch(String name, String sourceClassName, String targetClassName, boolean existsAtTarget,
            int inputChecksum, byte[] patch) {

        @Override
        public String toString() {
            return String.format(
                    "%s : %s => %s (%b) size %d",
                    name,
                    sourceClassName,
                    targetClassName,
                    existsAtTarget,
                    patch.length);
        }
    }
}
