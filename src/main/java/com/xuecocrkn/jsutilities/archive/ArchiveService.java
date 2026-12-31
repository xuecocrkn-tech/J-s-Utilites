package com.xuecocrkn.jsutilities.archive;

import com.xuecocrkn.jsutilities.ArchiveConfig;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveOpenCallback;
import net.sf.sevenzipjbinding.IArchiveOpenVolumeCallback;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IInStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream;
import net.sf.sevenzipjbinding.simple.ISimpleInArchiveItem;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/** Filesystem and archive operations. All paths are relative to the world's private archive directory. */
public final class ArchiveService {
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int LIST_LIMIT = 100;

    private ArchiveService() {
    }

    public record Limits(int maxEntries, long maxUncompressedBytes, double maxCompressionRatio) {
        public Limits {
            if (maxEntries < 1 || maxUncompressedBytes < 1 || maxCompressionRatio < 0) {
                throw new IllegalArgumentException("Archive limits must be positive.");
            }
        }

        public static Limits configured() {
            return new Limits(ArchiveConfig.MAX_ARCHIVE_ENTRIES.get(),
                    ArchiveConfig.MAX_UNCOMPRESSED_BYTES.get(), ArchiveConfig.MAX_COMPRESSION_RATIO.get());
        }
    }

    public interface Progress {
        void update(long completed, long total, String currentEntry);

        default void checkCancelled() throws IOException {
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("Operation cancelled.");
            }
        }

        Progress NONE = (completed, total, currentEntry) -> { };
    }

    public record ListedEntry(String name, long uncompressedBytes, long compressedBytes, boolean directory) {
    }

    /** Creates/validates the dedicated archive directory under the given world root. */
    public static Path archiveRoot(Path worldRoot) throws IOException {
        Path realWorld = worldRoot.toAbsolutePath().normalize().toRealPath();
        Path data = createChildDirectory(realWorld, "data");
        Path mod = createChildDirectory(data, "jsutilities");
        return createChildDirectory(mod, "archives").toRealPath(LinkOption.NOFOLLOW_LINKS);
    }

    public static Path resolveUserPath(Path root, String value) throws IOException {
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0) {
            throw new IOException("A non-empty relative path is required.");
        }
        String portable = value.replace('\\', '/');
        if (portable.startsWith("/") || portable.matches("(?i)^[a-z]:.*")) {
            throw new IOException("Absolute paths are not allowed; paths must stay inside the archive folder.");
        }
        Path relative = Path.of(portable);
        if (relative.isAbsolute()) {
            throw new IOException("Absolute paths are not allowed.");
        }
        Path safeRoot = root.toAbsolutePath().normalize();
        Path resolved = safeRoot.resolve(relative).normalize();
        if (!resolved.startsWith(safeRoot) || resolved.equals(safeRoot)) {
            throw new IOException("The path escapes the archive folder.");
        }
        rejectExistingSymlinkComponents(safeRoot, resolved);
        return resolved;
    }

    public static Path packZip(Path root, String sourceName, String targetName, char[] password,
                               int compressionLevel, Progress progress) throws IOException {
        if (compressionLevel < 0 || compressionLevel > 9) {
            throw new IOException("Compression level must be between 0 and 9.");
        }
        Path source = resolveUserPath(root, sourceName);
        Path target = resolveUserPath(root, targetName);
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(source)) {
            throw new IOException("The source does not exist or is a symbolic link.");
        }
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The source must be a regular file or directory.");
        }
        if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) && target.startsWith(source)) {
            throw new IOException("The output archive cannot be created inside the source folder.");
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The output already exists; choose a new target name.");
        }
        ensureParentDirectories(root, target.getParent());
        rejectSourceSymlinks(source);
        progress.checkCancelled();

        ZipParameters parameters = new ZipParameters();
        if (compressionLevel == 0) {
            parameters.setCompressionMethod(CompressionMethod.STORE);
        } else {
            parameters.setCompressionMethod(CompressionMethod.DEFLATE);
            parameters.setCompressionLevel(toZipCompressionLevel(compressionLevel));
        }
        boolean encrypted = password != null && password.length > 0;
        if (encrypted) {
            parameters.setEncryptFiles(true);
            parameters.setEncryptionMethod(EncryptionMethod.AES);
            parameters.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        }

        ZipFile zip = encrypted ? new ZipFile(target.toFile(), password) : new ZipFile(target.toFile());
        zip.setRunInThread(true);
        net.lingala.zip4j.progress.ProgressMonitor monitor = zip.getProgressMonitor();
        try {
            if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                zip.addFolder(source.toFile(), parameters);
            } else {
                zip.addFile(source.toFile(), parameters);
            }
            while (monitor.getState() == net.lingala.zip4j.progress.ProgressMonitor.State.BUSY) {
                try {
                    progress.checkCancelled();
                } catch (IOException e) {
                    cancelZipTaskAndWait(monitor);
                    throw e;
                }
                if (monitor.getResult() == net.lingala.zip4j.progress.ProgressMonitor.Result.ERROR) {
                    throw new IOException("ZIP creation failed.");
                }
                progress.update(monitor.getPercentDone(), 100, source.getFileName().toString());
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    monitor.setCancelAllTasks(true);
                    Thread.currentThread().interrupt();
                    throw new IOException("Operation cancelled.", e);
                }
            }
            if (monitor.getResult() == net.lingala.zip4j.progress.ProgressMonitor.Result.CANCELLED) {
                throw new IOException("Operation cancelled.");
            }
            if (monitor.getResult() == net.lingala.zip4j.progress.ProgressMonitor.Result.ERROR) {
                throw new IOException("ZIP creation failed.");
            }
            return target;
        } catch (net.lingala.zip4j.exception.ZipException e) {
            cancelZipTaskAndWait(monitor);
            Files.deleteIfExists(target);
            throw new IOException("ZIP creation failed.", e);
        } catch (IOException | RuntimeException e) {
            cancelZipTaskAndWait(monitor);
            Files.deleteIfExists(target);
            throw e;
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    public static Path unpack(Path root, String archiveName, String targetName, char[] password,
                              Limits limits, Progress progress) throws IOException {
        Path archive = resolveUserPath(root, archiveName);
        Path target = targetName == null ? root : resolveUserPath(root, targetName);
        requireRegularFile(archive);
        ensureDirectoryInsideRoot(root, target);
        try {
            if (isRar(archive)) {
                extractRar(root, archive, target, password, limits, progress);
            } else if (isZip(archive)) {
                extractZip(root, archive, target, password, limits, progress);
            } else {
                throw new IOException("Only ZIP and RAR archives can be extracted.");
            }
            return target;
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    public static List<ListedEntry> list(Path root, String archiveName, char[] password,
                                         Limits limits) throws IOException {
        Path archive = resolveUserPath(root, archiveName);
        requireRegularFile(archive);
        try {
            if (isRar(archive)) {
                return listRar(archive, password, limits);
            }
            if (isZip(archive)) {
                return listZip(archive, password, limits);
            }
            throw new IOException("Only ZIP and RAR archives can be listed.");
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    public static void test(Path root, String archiveName, char[] password,
                            Limits limits, Progress progress) throws IOException {
        Path archive = resolveUserPath(root, archiveName);
        requireRegularFile(archive);
        try {
            if (isRar(archive)) {
                testRar(archive, password, limits, progress);
            } else if (isZip(archive)) {
                testZip(archive, password, limits, progress);
            } else {
                throw new IOException("Only ZIP and RAR archives can be tested.");
            }
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    private static void extractZip(Path root, Path archive, Path target, char[] password,
                                   Limits limits, Progress progress) throws IOException {
        ZipFile zip = password == null ? new ZipFile(archive.toFile()) : new ZipFile(archive.toFile(), password);
        List<FileHeader> headers;
        try {
            headers = zip.getFileHeaders();
        } catch (net.lingala.zip4j.exception.ZipException e) {
            throw new IOException("Could not read ZIP headers; the archive may be corrupt or require a password.", e);
        }
        validateCount(headers.size(), limits);
        long declaredTotal = 0;
        List<Path> destinations = new ArrayList<>(headers.size());
        for (FileHeader header : headers) {
            progress.checkCancelled();
            String name = header.getFileName();
            Path destination = resolveEntry(target, name);
            if (isZipSymlink(header)) {
                throw new IOException("Symbolic-link entries are not extracted: " + safeName(name));
            }
            long size = Math.max(0, header.getUncompressedSize());
            declaredTotal = addWithinLimit(declaredTotal, size, limits);
            checkRatio(size, header.getCompressedSize(), limits);
            rejectExistingSymlinkComponents(target, destination);
            destinations.add(destination);
        }
        ensureDirectoryInsideRoot(root, target);
        long completed = 0;
        long actualTotal = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        for (int i = 0; i < headers.size(); i++) {
            progress.checkCancelled();
            FileHeader header = headers.get(i);
            Path destination = destinations.get(i);
            if (header.isDirectory()) {
                createSafeDirectories(root, destination);
                progress.update(++completed, headers.size(), header.getFileName());
                continue;
            }
            createSafeDirectories(root, destination.getParent());
            if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Refusing to overwrite an existing path: " + safeName(header.getFileName()));
            }
            Path temp = Files.createTempFile(destination.getParent(), ".jsutilities-", ".tmp");
            long entryWritten = 0;
            try (InputStream in = zip.getInputStream(header);
                 OutputStream out = Files.newOutputStream(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    progress.checkCancelled();
                    entryWritten = addWithinLimit(entryWritten, read, limits);
                    actualTotal = addWithinLimit(actualTotal, read, limits);
                    out.write(buffer, 0, read);
                    progress.update(actualTotal, declaredTotal, header.getFileName());
                }
                if (entryWritten != header.getUncompressedSize()) {
                    throw new IOException("ZIP entry size mismatch: " + safeName(header.getFileName()));
                }
                if (Files.isSymbolicLink(destination.getParent())) {
                    throw new IOException("A symbolic link appeared in the destination tree.");
                }
                Files.move(temp, destination);
            } catch (net.lingala.zip4j.exception.ZipException e) {
                throw new IOException("Could not extract ZIP entry; check the password and archive integrity.", e);
            } finally {
                Files.deleteIfExists(temp);
            }
            progress.update(++completed, headers.size(), header.getFileName());
        }
    }

    private static List<ListedEntry> listZip(Path archive, char[] password, Limits limits) throws IOException {
        ZipFile zip = password == null ? new ZipFile(archive.toFile()) : new ZipFile(archive.toFile(), password);
        try {
            List<FileHeader> headers = zip.getFileHeaders();
            validateCount(headers.size(), limits);
            long total = 0;
            List<ListedEntry> entries = new ArrayList<>();
            for (FileHeader header : headers) {
                Path relative = validateEntryName(header.getFileName());
                if (isZipSymlink(header)) {
                    throw new IOException("Archive contains a symbolic-link entry: " + safeName(header.getFileName()));
                }
                long size = Math.max(0, header.getUncompressedSize());
                total = addWithinLimit(total, size, limits);
                checkRatio(size, header.getCompressedSize(), limits);
                entries.add(new ListedEntry(relative.toString().replace('\\', '/'), size,
                        Math.max(0, header.getCompressedSize()), header.isDirectory()));
            }
            return entries;
        } catch (net.lingala.zip4j.exception.ZipException e) {
            throw new IOException("Could not read ZIP headers; the archive may be corrupt or require a password.", e);
        }
    }

    private static void testZip(Path archive, char[] password, Limits limits, Progress progress) throws IOException {
        ZipFile zip = password == null ? new ZipFile(archive.toFile()) : new ZipFile(archive.toFile(), password);
        List<FileHeader> headers;
        try {
            headers = zip.getFileHeaders();
        } catch (net.lingala.zip4j.exception.ZipException e) {
            throw new IOException("Could not read ZIP headers; the archive may be corrupt or require a password.", e);
        }
        validateCount(headers.size(), limits);
        long declared = 0;
        for (FileHeader header : headers) {
            long size = Math.max(0, header.getUncompressedSize());
            declared = addWithinLimit(declared, size, limits);
            checkRatio(size, header.getCompressedSize(), limits);
            validateEntryName(header.getFileName());
            if (isZipSymlink(header)) {
                throw new IOException("Archive contains a symbolic-link entry.");
            }
        }
        byte[] buffer = new byte[BUFFER_SIZE];
        long completed = 0;
        long totalRead = 0;
        for (FileHeader header : headers) {
            progress.checkCancelled();
            if (!header.isDirectory()) {
                try (InputStream in = zip.getInputStream(header)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        progress.checkCancelled();
                        totalRead = addWithinLimit(totalRead, read, limits);
                        progress.update(totalRead, declared, header.getFileName());
                    }
                } catch (net.lingala.zip4j.exception.ZipException e) {
                    throw new IOException("ZIP verification failed; the password may be wrong or the archive corrupt.", e);
                }
            }
            progress.update(++completed, headers.size(), header.getFileName());
        }
    }

    private static void extractRar(Path root, Path archivePath, Path target, char[] password,
                                   Limits limits, Progress progress) throws IOException {
        try (OpenedRar opened = openRar(archivePath, password)) {
            List<ISimpleInArchiveItem> items = Arrays.asList(opened.archive.getSimpleInterface().getArchiveItems());
            validateCount(items.size(), limits);
            long declaredTotal = validateRarItems(items, target, limits);
            ensureDirectoryInsideRoot(root, target);
            AtomicLong actualTotal = new AtomicLong();
            long done = 0;
            for (ISimpleInArchiveItem item : items) {
                progress.checkCancelled();
                String name = item.getPath();
                Path destination = resolveEntry(target, name);
                if (item.isFolder()) {
                    createSafeDirectories(root, destination);
                } else {
                    createSafeDirectories(root, destination.getParent());
                    if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("Refusing to overwrite an existing path: " + safeName(name));
                    }
                    Path temp = Files.createTempFile(destination.getParent(), ".jsutilities-", ".tmp");
                    try {
                        long expected = item.getSize() == null ? -1 : item.getSize();
                        AtomicLong entryWritten = new AtomicLong();
                        ExtractOperationResult result;
                        try (OutputStream out = Files.newOutputStream(temp, StandardOpenOption.WRITE,
                                StandardOpenOption.TRUNCATE_EXISTING)) {
                            result = item.extractSlow(data -> {
                                if (Thread.currentThread().isInterrupted()) {
                                    throw new SevenZipException("Operation cancelled.");
                                }
                                long current;
                                long total;
                                try {
                                    current = addWithinLimit(entryWritten.get(), data.length, limits);
                                    total = addWithinLimit(actualTotal.get(), data.length, limits);
                                } catch (IOException e) {
                                    throw new SevenZipException(e.getMessage(), e);
                                }
                                if (expected >= 0 && current > expected) {
                                    throw new SevenZipException("Extracted item exceeds its declared size.");
                                }
                                entryWritten.set(current);
                                actualTotal.set(total);
                                progress.update(total, declaredTotal, name);
                                try {
                                    out.write(data);
                                    return data.length;
                                } catch (IOException e) {
                                    throw new SevenZipException("Could not write extracted data.", e);
                                }
                            }, password == null ? null : new String(password));
                        }
                        if (result != ExtractOperationResult.OK || (expected >= 0 && entryWritten.get() != expected)) {
                            throw new IOException("RAR entry verification failed; check the password and archive integrity.");
                        }
                        if (Files.isSymbolicLink(destination.getParent())) {
                            throw new IOException("A symbolic link appeared in the destination tree.");
                        }
                        Files.move(temp, destination);
                    } catch (SevenZipException e) {
                        throw new IOException("RAR extraction failed; the password may be wrong or the archive corrupt.", e);
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                }
                progress.update(++done, items.size(), name);
            }
            if (actualTotal.get() > limits.maxUncompressedBytes()) {
                throw new IOException("Archive exceeds the configured uncompressed-size limit.");
            }
        } catch (SevenZipException e) {
            throw new IOException("Could not open or extract the RAR archive; check the password and all volume files.", e);
        }
    }

    private static List<ListedEntry> listRar(Path archivePath, char[] password, Limits limits) throws IOException {
        try (OpenedRar opened = openRar(archivePath, password)) {
            List<ISimpleInArchiveItem> items = Arrays.asList(opened.archive.getSimpleInterface().getArchiveItems());
            validateCount(items.size(), limits);
            long total = 0;
            List<ListedEntry> entries = new ArrayList<>();
            for (ISimpleInArchiveItem item : items) {
                Path safeName = validateEntryName(item.getPath());
                long size = item.getSize() == null ? 0 : Math.max(0, item.getSize());
                total = addWithinLimit(total, size, limits);
                Long packed = item.getPackedSize();
                if (packed != null && packed > 0) {
                    checkRatio(size, packed, limits);
                }
                entries.add(new ListedEntry(safeName.toString().replace('\\', '/'), size,
                        packed == null ? 0 : Math.max(0, packed), item.isFolder()));
            }
            return entries;
        } catch (SevenZipException e) {
            throw new IOException("Could not read RAR headers; the archive may be corrupt or require a password.", e);
        }
    }

    private static void testRar(Path archivePath, char[] password, Limits limits, Progress progress) throws IOException {
        try (OpenedRar opened = openRar(archivePath, password)) {
            List<ISimpleInArchiveItem> items = Arrays.asList(opened.archive.getSimpleInterface().getArchiveItems());
            validateCount(items.size(), limits);
            long declaredTotal = validateRarItems(items, archivePath.getParent(), limits);
            AtomicLong totalWritten = new AtomicLong();
            long done = 0;
            for (ISimpleInArchiveItem item : items) {
                progress.checkCancelled();
                if (!item.isFolder()) {
                    Long expected = item.getSize();
                    AtomicLong entryWritten = new AtomicLong();
                    ExtractOperationResult result = item.extractSlow(data -> {
                        if (Thread.currentThread().isInterrupted()) {
                            throw new SevenZipException("Operation cancelled.");
                        }
                        long entry;
                        long total;
                        try {
                            entry = addWithinLimit(entryWritten.get(), data.length, limits);
                            total = addWithinLimit(totalWritten.get(), data.length, limits);
                        } catch (IOException e) {
                            throw new SevenZipException(e.getMessage(), e);
                        }
                        if (expected != null && entry > expected) {
                            throw new SevenZipException("Extracted item exceeds its declared size.");
                        }
                        entryWritten.set(entry);
                        totalWritten.set(total);
                        progress.update(total, declaredTotal, item.getPath());
                        return data.length;
                    }, password == null ? null : new String(password));
                    if (result != ExtractOperationResult.OK || (expected != null && entryWritten.get() != expected)) {
                        throw new IOException("RAR verification failed; the password may be wrong or the archive corrupt.");
                    }
                }
                progress.update(++done, items.size(), item.getPath());
            }
        } catch (SevenZipException e) {
            throw new IOException("RAR verification failed; the password may be wrong or the archive corrupt.", e);
        }
    }

    private static long validateRarItems(List<ISimpleInArchiveItem> items, Path target, Limits limits)
            throws IOException, SevenZipException {
        long total = 0;
        for (ISimpleInArchiveItem item : items) {
            String name = item.getPath();
            resolveEntry(target, name);
            Long size = item.getSize();
            long uncompressed = size == null ? 0 : Math.max(0, size);
            total = addWithinLimit(total, uncompressed, limits);
            Long packed = item.getPackedSize();
            if (packed != null && packed > 0) {
                checkRatio(uncompressed, packed, limits);
            }
        }
        return total;
    }

    private static OpenedRar openRar(Path archive, char[] password) throws IOException, SevenZipException {
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(archive)) {
            throw new IOException("RAR archive is not a regular file.");
        }
        RarVolumeCallback callback = new RarVolumeCallback(archive, password);
        try {
            IInStream firstStream = callback.getStream(archive.toString());
            if (firstStream == null) {
                throw new IOException("Could not open the first RAR volume.");
            }
            IInArchive opened = SevenZip.openInArchive(ArchiveFormat.RAR, firstStream, callback);
            return new OpenedRar(opened, callback);
        } catch (Exception e) {
            try {
                callback.close();
            } catch (IOException ignored) {
            }
            if (e instanceof SevenZipException sevenZipException) {
                throw sevenZipException;
            }
            if (e instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("Could not open the RAR archive.", e);
        }
    }

    private static final class OpenedRar implements AutoCloseable {
        private final IInArchive archive;
        private final RarVolumeCallback callback;

        private OpenedRar(IInArchive archive, RarVolumeCallback callback) {
            this.archive = archive;
            this.callback = callback;
        }

        @Override
        public void close() throws IOException {
            try {
                archive.close();
            } catch (SevenZipException e) {
                throw new IOException("Could not close the RAR archive.", e);
            } finally {
                callback.close();
            }
        }
    }

    private static final class RarVolumeCallback implements IArchiveOpenVolumeCallback,
            IArchiveOpenCallback, ICryptoGetTextPassword, AutoCloseable {
        private final Path firstArchive;
        private final Path parent;
        private final String stem;
        private final char[] password;
        private final List<RandomAccessFile> openedFiles = new ArrayList<>();
        private String currentName;

        private RarVolumeCallback(Path firstArchive, char[] password) throws IOException {
            this.firstArchive = firstArchive.toAbsolutePath().normalize();
            this.parent = this.firstArchive.getParent();
            this.password = password;
            String file = this.firstArchive.getFileName().toString();
            this.stem = file.replaceFirst("(?i)\\.part\\d+\\.rar$", "")
                    .replaceFirst("(?i)\\.rar$", "")
                    .replaceFirst("(?i)\\.r\\d{2,3}$", "");
        }

        @Override
        public Object getProperty(PropID propID) {
            return propID == PropID.NAME ? currentName : null;
        }

        @Override
        public IInStream getStream(String filename) throws SevenZipException {
            try {
                Path requested = Path.of(filename);
                if (!requested.isAbsolute()) {
                    requested = parent.resolve(requested.getFileName());
                }
                requested = requested.toAbsolutePath().normalize();
                String volumeName = requested.getFileName().toString();
                Pattern allowed = Pattern.compile("(?i)^" + Pattern.quote(stem)
                        + "(?:\\.part\\d+\\.rar|\\.r\\d{2,3}|\\.rar)$");
                if (!parent.equals(requested.getParent()) || !allowed.matcher(volumeName).matches()
                        || Files.isSymbolicLink(requested)
                        || !Files.isRegularFile(requested, LinkOption.NOFOLLOW_LINKS)) {
                    return null;
                }
                RandomAccessFile file = new RandomAccessFile(requested.toFile(), "r");
                openedFiles.add(file);
                currentName = requested.toString();
                return new RandomAccessFileInStream(file);
            } catch (IOException | RuntimeException e) {
                throw new SevenZipException("Could not open a RAR volume.", e);
            }
        }

        @Override
        public void setTotal(Long files, Long bytes) {
        }

        @Override
        public void setCompleted(Long files, Long bytes) {
        }

        @Override
        public String cryptoGetTextPassword() {
            return password == null ? null : new String(password);
        }

        @Override
        public void close() throws IOException {
            IOException failure = null;
            for (RandomAccessFile file : openedFiles) {
                try {
                    file.close();
                } catch (IOException e) {
                    failure = e;
                }
            }
            openedFiles.clear();
            if (failure != null) {
                throw failure;
            }
        }
    }

    private static void ensureDirectoryInsideRoot(Path root, Path directory) throws IOException {
        if (directory == null || !directory.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize())) {
            throw new IOException("Destination is outside the archive folder.");
        }
        createSafeDirectories(root, directory);
    }

    private static void createSafeDirectories(Path root, Path directory) throws IOException {
        Path safeRoot = root.toAbsolutePath().normalize();
        Path path = directory.toAbsolutePath().normalize();
        if (!path.startsWith(safeRoot)) {
            throw new IOException("Destination is outside the archive folder.");
        }
        Path current = safeRoot;
        if (Files.isSymbolicLink(current)) {
            throw new IOException("Archive root must not be a symbolic link.");
        }
        Path relative = safeRoot.relativize(path);
        for (Path segment : relative) {
            current = current.resolve(segment);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Destination contains a symbolic link or non-directory component.");
                }
            } else {
                Files.createDirectory(current);
            }
        }
    }

    private static Path createChildDirectory(Path parent, String child) throws IOException {
        Path path = parent.resolve(child);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Unsafe archive directory component: " + child);
            }
        } else {
            Files.createDirectory(path);
        }
        return path;
    }

    private static void ensureParentDirectories(Path root, Path parent) throws IOException {
        if (parent == null) {
            throw new IOException("Target directory is invalid.");
        }
        createSafeDirectories(root, parent);
    }

    private static void rejectExistingSymlinkComponents(Path root, Path destination) throws IOException {
        Path safeRoot = root.toAbsolutePath().normalize();
        Path safeDestination = destination.toAbsolutePath().normalize();
        if (!safeDestination.startsWith(safeRoot)) {
            throw new IOException("Path escapes the archive folder.");
        }
        Path current = safeRoot;
        if (Files.isSymbolicLink(current)) {
            throw new IOException("Archive root must not be a symbolic link.");
        }
        for (Path segment : safeRoot.relativize(safeDestination)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic links are not allowed in archive paths.");
            }
        }
    }

    private static void rejectSourceSymlinks(Path source) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (Files.isSymbolicLink(dir)) {
                    throw new IOException("Symbolic links are not allowed in archive sources.");
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (Files.isSymbolicLink(file) || !attrs.isRegularFile()) {
                    throw new IOException("Archive sources may contain regular files and directories only.");
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void requireRegularFile(Path path) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Archive file does not exist or is not a regular file.");
        }
    }

    private static Path resolveEntry(Path target, String name) throws IOException {
        Path relative = validateEntryName(name);
        Path normalizedRoot = target.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(relative).normalize();
        if (!resolved.startsWith(normalizedRoot)) {
            throw new IOException("Archive entry escapes the destination folder.");
        }
        return resolved;
    }

    private static Path validateEntryName(String name) throws IOException {
        if (name == null || name.isBlank() || name.indexOf('\0') >= 0) {
            throw new IOException("Archive contains an empty or invalid entry path.");
        }
        String portable = name.replace('\\', '/');
        if (portable.startsWith("/") || portable.matches("(?i)^[a-z]:.*")) {
            throw new IOException("Archive contains an absolute entry path.");
        }
        Path relative = Path.of(portable).normalize();
        if (relative.isAbsolute() || relative.getNameCount() == 0 || relative.startsWith("..")) {
            throw new IOException("Archive entry escapes the destination folder.");
        }
        return relative;
    }

    private static boolean isZipSymlink(FileHeader header) {
        byte[] attributes = header.getExternalFileAttributes();
        int hostSystem = (header.getVersionMadeBy() >>> 8) & 0xff;
        if (attributes == null || attributes.length < 4 || (hostSystem != 3 && hostSystem != 19)) {
            return false;
        }
        int unixMode = ((attributes[3] & 0xff) << 8) | (attributes[2] & 0xff);
        return (unixMode & 0xf000) == 0xa000;
    }

    private static void cancelZipTaskAndWait(net.lingala.zip4j.progress.ProgressMonitor monitor) {
        if (monitor.getState() != net.lingala.zip4j.progress.ProgressMonitor.State.BUSY) {
            return;
        }
        monitor.setCancelAllTasks(true);
        boolean interrupted = Thread.interrupted();
        while (monitor.getState() == net.lingala.zip4j.progress.ProgressMonitor.State.BUSY) {
            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                interrupted = true;
                monitor.setCancelAllTasks(true);
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static long addWithinLimit(long current, long amount, Limits limits) throws IOException {
        if (amount < 0 || current > limits.maxUncompressedBytes() - amount) {
            throw new IOException("Archive exceeds the configured uncompressed-size limit.");
        }
        return current + amount;
    }

    private static void validateCount(int count, Limits limits) throws IOException {
        if (count > limits.maxEntries()) {
            throw new IOException("Archive exceeds the configured entry-count limit.");
        }
    }

    private static void checkRatio(long uncompressed, long compressed, Limits limits) throws IOException {
        double maximum = limits.maxCompressionRatio();
        if (maximum <= 0 || uncompressed <= 0) {
            return;
        }
        if (compressed <= 0 || (double) uncompressed / (double) compressed > maximum) {
            throw new IOException("Archive entry exceeds the configured compression-ratio limit.");
        }
    }

    private static String safeName(String name) {
        return name == null ? "<unknown>" : name.replace('\n', '_').replace('\r', '_');
    }

    private static boolean isRar(Path archive) {
        String name = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".rar");
    }

    private static boolean isZip(Path archive) {
        return archive.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    private static CompressionLevel toZipCompressionLevel(int level) {
        if (level == 1) {
            return CompressionLevel.FASTEST;
        }
        if (level <= 3) {
            return CompressionLevel.FAST;
        }
        if (level <= 6) {
            return CompressionLevel.NORMAL;
        }
        return CompressionLevel.MAXIMUM;
    }
}
