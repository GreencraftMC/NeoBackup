package ms.maomer.neobackup.backup;

import com.github.luben.zstd.ZstdOutputStream;
import ms.maomer.neobackup.NeoBackupConfig;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class CompressionUtil {
    private static final Logger LOGGER = LogManager.getLogger("NeoBackup");
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int ZSTD_COMPRESSION_LEVEL = 3;

    private CompressionUtil() {
    }

    private static boolean shouldSkip(ExcludedFilesMatcher matcher, Path file, boolean directory) {
        if (matcher.matches(file, directory)) {
            String fileName = file.getFileName() != null ? file.getFileName().toString() : file.toString();
            LOGGER.info("[NeoBackup] Skipping: " + fileName);
            return true;
        }
        return false;
    }

    private static String relativeEntryName(Path sourceDir, Path file) {
        return sourceDir.relativize(file).toString().replace('\\', '/');
    }

    public static void compressWithZstd(Path sourceDir, Path targetFile, NeoBackupConfig config) throws IOException {
        LOGGER.info("Compressing with zstd: " + sourceDir + " -> " + targetFile);

        byte[] buffer = new byte[BUFFER_SIZE];
        ExcludedFilesMatcher exclusions = ExcludedFilesMatcher.create(sourceDir, config.getExcludedFiles());

        try (OutputStream out = Files.newOutputStream(targetFile);
             ZstdOutputStream zstdOut = new ZstdOutputStream(out, ZSTD_COMPRESSION_LEVEL);
             TarArchiveOutputStream tarOut = new TarArchiveOutputStream(zstdOut)) {

            tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tarOut.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);

            Files.walkFileTree(sourceDir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (!sourceDir.equals(dir) && shouldSkip(exclusions, dir, true)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    String entryName = relativeEntryName(sourceDir, dir);
                    if (!entryName.isEmpty()) {
                        TarArchiveEntry entry = new TarArchiveEntry(dir.toFile(), entryName + "/");
                        tarOut.putArchiveEntry(entry);
                        tarOut.closeArchiveEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (shouldSkip(exclusions, file, false)) {
                        return FileVisitResult.CONTINUE;
                    }

                    String entryName = relativeEntryName(sourceDir, file);
                    long size;
                    InputStream opened;
                    try {
                        size = Files.size(file);
                        opened = Files.newInputStream(file);
                    } catch (NoSuchFileException e) {
                        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                            LOGGER.warn("[NeoBackup] File disappeared during backup, skipping: " + file);
                            return FileVisitResult.CONTINUE;
                        }
                        throw e;
                    }

                    try (InputStream in = opened) {
                        TarArchiveEntry entry = new TarArchiveEntry(file.toFile(), entryName);
                        entry.setSize(size);
                        tarOut.putArchiveEntry(entry);

                        long remaining = size;
                        while (remaining > 0) {
                            int toRead = (int) Math.min(buffer.length, remaining);
                            int bytesRead = in.read(buffer, 0, toRead);
                            if (bytesRead == -1) {
                                break;
                            }
                            tarOut.write(buffer, 0, bytesRead);
                            remaining -= bytesRead;
                        }

                        if (remaining > 0) {
                            LOGGER.warn("[NeoBackup] File shrank during backup, padding: " + entryName);
                            byte[] zeros = new byte[BUFFER_SIZE];
                            while (remaining > 0) {
                                int toWrite = (int) Math.min(zeros.length, remaining);
                                tarOut.write(zeros, 0, toWrite);
                                remaining -= toWrite;
                            }
                        } else if (in.read() != -1) {
                            LOGGER.warn("[NeoBackup] File grew during backup, truncating entry: " + entryName);
                        }

                        tarOut.closeArchiveEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                    if (exc instanceof NoSuchFileException
                        && !sourceDir.equals(file)
                        && !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                        LOGGER.warn("[NeoBackup] Path disappeared during backup, skipping: " + file);
                        return FileVisitResult.CONTINUE;
                    }
                    throw exc;
                }
            });
        }

        LOGGER.info("Zstd compression completed: " + targetFile);
    }

    public static void compressWithZip(Path sourceDir, Path targetFile, NeoBackupConfig config) throws IOException {
        LOGGER.info("Compressing with zip: " + sourceDir + " -> " + targetFile);

        byte[] buffer = new byte[BUFFER_SIZE];
        ExcludedFilesMatcher exclusions = ExcludedFilesMatcher.create(sourceDir, config.getExcludedFiles());

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(targetFile))) {
            Files.walkFileTree(sourceDir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (!sourceDir.equals(dir) && shouldSkip(exclusions, dir, true)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    String entryName = relativeEntryName(sourceDir, dir);
                    if (!entryName.isEmpty()) {
                        zos.putNextEntry(new ZipEntry(entryName + "/"));
                        zos.closeEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (shouldSkip(exclusions, file, false)) {
                        return FileVisitResult.CONTINUE;
                    }

                    InputStream opened;
                    try {
                        opened = Files.newInputStream(file);
                    } catch (NoSuchFileException e) {
                        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                            LOGGER.warn("[NeoBackup] File disappeared during backup, skipping: " + file);
                            return FileVisitResult.CONTINUE;
                        }
                        throw e;
                    }

                    String entryName = relativeEntryName(sourceDir, file);
                    try (InputStream in = opened) {
                        zos.putNextEntry(new ZipEntry(entryName));

                        int bytesRead;
                        while ((bytesRead = in.read(buffer)) != -1) {
                            zos.write(buffer, 0, bytesRead);
                        }

                        zos.closeEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                    if (exc instanceof NoSuchFileException
                        && !sourceDir.equals(file)
                        && !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                        LOGGER.warn("[NeoBackup] Path disappeared during backup, skipping: " + file);
                        return FileVisitResult.CONTINUE;
                    }
                    throw exc;
                }
            });
        }

        LOGGER.info("Zip compression completed: " + targetFile);
    }
}
