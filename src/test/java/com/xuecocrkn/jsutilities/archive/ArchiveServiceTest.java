package com.xuecocrkn.jsutilities.archive;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import net.lingala.zip4j.model.ZipParameters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchiveServiceTest {
    @TempDir
    Path tempDir;

    private Path archiveRoot;
    private final ArchiveService.Limits normalLimits = new ArchiveService.Limits(1_000, 64L * 1024 * 1024, 1_000.0);

    @BeforeEach
    void setUp() throws IOException {
        archiveRoot = Files.createDirectory(tempDir.resolve("archives"));
    }

    @Test
    void packAndUnpackPreservesNestedDirectoryStructure() throws Exception {
        Path source = Files.createDirectories(archiveRoot.resolve("source/nested"));
        Files.writeString(source.resolve("data.txt"), "J's Utilities archive test", StandardCharsets.UTF_8);

        ArchiveService.packZip(archiveRoot, "source", "roundtrip.zip", null, 6, ArchiveService.Progress.NONE);
        ArchiveService.unpack(archiveRoot, "roundtrip.zip", "output", null, normalLimits, ArchiveService.Progress.NONE);

        assertEquals("J's Utilities archive test",
                Files.readString(archiveRoot.resolve("output/source/nested/data.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void encryptedZipUsesAes256AndRejectsWrongPassword() throws Exception {
        Files.writeString(archiveRoot.resolve("secret.txt"), "confidential", StandardCharsets.UTF_8);
        char[] packPassword = "correct-horse-battery".toCharArray();
        ArchiveService.packZip(archiveRoot, "secret.txt", "encrypted.zip", packPassword, 6, ArchiveService.Progress.NONE);

        assertThrows(IOException.class, () -> ArchiveService.unpack(archiveRoot, "encrypted.zip", "bad-output",
                "incorrect".toCharArray(), normalLimits, ArchiveService.Progress.NONE));

        ArchiveService.unpack(archiveRoot, "encrypted.zip", "good-output", "correct-horse-battery".toCharArray(),
                normalLimits, ArchiveService.Progress.NONE);
        assertEquals("confidential", Files.readString(archiveRoot.resolve("good-output/secret.txt"), StandardCharsets.UTF_8));
        ZipFile encrypted = new ZipFile(archiveRoot.resolve("encrypted.zip").toFile(),
                "correct-horse-battery".toCharArray());
        var header = encrypted.getFileHeaders().get(0);
        assertTrue(encrypted.isEncrypted());
        assertEquals(EncryptionMethod.AES, header.getEncryptionMethod());
        assertEquals(AesKeyStrength.KEY_STRENGTH_256, header.getAesExtraDataRecord().getAesKeyStrength());
    }

    @Test
    void rejectsZipSlipEntriesBeforeWritingOutsideTarget() throws Exception {
        Path malicious = archiveRoot.resolve("slip.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(malicious))) {
            out.putNextEntry(new ZipEntry("../../escape.txt"));
            out.write("outside".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }

        assertThrows(IOException.class, () -> ArchiveService.unpack(archiveRoot, "slip.zip", "out", null,
                normalLimits, ArchiveService.Progress.NONE));
        assertFalse(Files.exists(archiveRoot.getParent().resolve("escape.txt")));
    }

    @Test
    void rejectsUnixSymlinkZipEntries() throws Exception {
        Path archive = archiveRoot.resolve("symlink.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive))) {
            out.putNextEntry(new ZipEntry("link"));
            out.write("target.txt".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        byte[] zipBytes = Files.readAllBytes(archive);
        boolean patched = false;
        for (int i = 0; i <= zipBytes.length - 46; i++) {
            if (zipBytes[i] == 0x50 && zipBytes[i + 1] == 0x4b
                    && zipBytes[i + 2] == 0x01 && zipBytes[i + 3] == 0x02) {
                zipBytes[i + 4] = 0x14;
                zipBytes[i + 5] = 0x03;
                zipBytes[i + 38] = 0;
                zipBytes[i + 39] = 0;
                zipBytes[i + 40] = (byte) 0xff;
                zipBytes[i + 41] = (byte) 0xa1;
                patched = true;
                break;
            }
        }
        assertTrue(patched, "expected to find the ZIP central-directory header");
        Files.write(archive, zipBytes);

        assertThrows(IOException.class, () -> ArchiveService.unpack(archiveRoot, "symlink.zip", "symlink-out",
                null, normalLimits, ArchiveService.Progress.NONE));
        assertFalse(Files.exists(archiveRoot.resolve("symlink-out/link")));
    }

    @Test
    void enforcesEntryCountAndUncompressedByteLimits() throws Exception {
        Path archive = archiveRoot.resolve("limits.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(archive))) {
            out.putNextEntry(new ZipEntry("one.txt"));
            out.write("first".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("two.txt"));
            out.write("second".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        ArchiveService.Limits countLimit = new ArchiveService.Limits(1, 100, 1_000.0);
        ArchiveService.Limits byteLimit = new ArchiveService.Limits(10, 5, 1_000.0);

        assertThrows(IOException.class, () -> ArchiveService.list(archiveRoot, "limits.zip", null, countLimit));
        assertThrows(IOException.class, () -> ArchiveService.unpack(archiveRoot, "limits.zip", "too-large", null,
                byteLimit, ArchiveService.Progress.NONE));
        assertFalse(Files.exists(archiveRoot.resolve("too-large/one.txt")));
    }

    @Test
    void rejectsHighlyCompressedBombByConfiguredRatio() throws Exception {
        Path bomb = archiveRoot.resolve("bomb.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(bomb))) {
            out.putNextEntry(new ZipEntry("repeated.txt"));
            byte[] block = "A".repeat(64 * 1024).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 16; i++) {
                out.write(block);
            }
            out.closeEntry();
        }
        ArchiveService.Limits strict = new ArchiveService.Limits(10, 2_000_000, 2.0);

        assertThrows(IOException.class, () -> ArchiveService.unpack(archiveRoot, "bomb.zip", "bomb-out", null,
                strict, ArchiveService.Progress.NONE));
        assertFalse(Files.exists(archiveRoot.resolve("bomb-out/repeated.txt")));
    }

    @Test
    void wrongPasswordOnEncryptedArchiveIsReportedAsOperationFailure() throws Exception {
        Path source = archiveRoot.resolve("payload.txt");
        Files.writeString(source, "payload", StandardCharsets.UTF_8);
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.AES);
        parameters.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        new ZipFile(archiveRoot.resolve("protected.zip").toFile(), "pw".toCharArray()).addFile(source.toFile(), parameters);

        assertThrows(IOException.class, () -> ArchiveService.test(archiveRoot, "protected.zip", "wrong".toCharArray(),
                normalLimits, ArchiveService.Progress.NONE));
    }

    @Test
    void rejectsCorruptZip() throws Exception {
        Files.writeString(archiveRoot.resolve("corrupt.zip"), "not a ZIP archive", StandardCharsets.UTF_8);

        assertThrows(IOException.class, () -> ArchiveService.test(archiveRoot, "corrupt.zip", null,
                normalLimits, ArchiveService.Progress.NONE));
    }

    @Test
    void refusesSymlinkDestinationComponents() throws Exception {
        Path external = Files.createDirectory(tempDir.resolve("external"));
        Files.createSymbolicLink(archiveRoot.resolve("linked"), external);

        assertThrows(IOException.class, () -> ArchiveService.resolveUserPath(archiveRoot, "linked/out.zip"));
        assertTrue(Files.list(external).findAny().isEmpty());
    }

    @Test
    void rejectsArchivePathsOutsideSafeRoot() {
        assertThrows(IOException.class, () -> ArchiveService.resolveUserPath(archiveRoot, "../escape.zip"));
        assertThrows(IOException.class, () -> ArchiveService.resolveUserPath(archiveRoot, "/tmp/escape.zip"));
    }
}
