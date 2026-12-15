package ms.maomer.neobackup.backup;

import ms.maomer.neobackup.NeoBackupConfig;
import ms.maomer.neobackup.ServerBridge;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class BackupManager {
    private static final Logger LOGGER = LogManager.getLogger("NeoBackup");
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final Object EXECUTOR_LOCK = new Object();
    private static ExecutorService backupExecutor;

    private BackupManager() {
    }

    private static ExecutorService getBackupExecutor() {
        synchronized (EXECUTOR_LOCK) {
            if (backupExecutor == null || backupExecutor.isShutdown()) {
                backupExecutor = Executors.newSingleThreadExecutor(r -> {
                    Thread thread = new Thread(r, "NeoBackup Compressor");
                    thread.setDaemon(true);
                    return thread;
                });
            }
            return backupExecutor;
        }
    }

    public static CompletableFuture<Void> performBackup(ServerBridge bridge, NeoBackupConfig config, boolean force) {
        LOGGER.info("[NeoBackup] Starting backup...");
        return saveWorldAsync(bridge).thenCompose(ignored -> {
            CompletableFuture<Void> result = new CompletableFuture<>();
            ExecutorService executor;
            try {
                executor = getBackupExecutor();
            } catch (Throwable t) {
                LOGGER.error("[NeoBackup] Failed to get backup executor: " + t.getMessage(), t);
                result.completeExceptionally(t);
                return result;
            }

            try {
                executor.execute(() -> {
                    try {
                        runBackup(bridge, config);
                        result.complete(null);
                    } catch (IOException e) {
                        LOGGER.error("[NeoBackup] Failed to create backup: " + e.getMessage());
                        result.completeExceptionally(e);
                    } catch (SecurityException e) {
                        LOGGER.error("[NeoBackup] Security error during backup: " + e.getMessage());
                        result.completeExceptionally(e);
                    } catch (Exception e) {
                        LOGGER.error("[NeoBackup] Unexpected error during backup: " + e.getMessage());
                        result.completeExceptionally(e);
                    } catch (Throwable t) {
                        LOGGER.error("[NeoBackup] Fatal error during backup: " + t.getMessage(), t);
                        result.completeExceptionally(t);
                    }
                });
            } catch (RejectedExecutionException e) {
                LOGGER.error("[NeoBackup] Backup executor unavailable: " + e.getMessage());
                result.completeExceptionally(e);
            }
            return result;
        });
    }

    private static void runBackup(ServerBridge bridge, NeoBackupConfig config) throws IOException {
        Path worldPath = bridge.worldsRootPath();
        if (!Files.isDirectory(worldPath)) {
            throw new IOException("World path does not exist or is not a directory: " + worldPath);
        }

        Path backupDir = getBackupDirectory(config);
        Files.createDirectories(backupDir);

        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        String backupFileName = "backup_" + timestamp;
        String compressionMethod = config.getCompressionMethod();

        createBackup(worldPath, backupDir, backupFileName, compressionMethod, config);
        LOGGER.info("[NeoBackup] Backup completed successfully!");

        cleanupOldBackups(backupDir, config);
    }

    private static CompletableFuture<Void> saveWorldAsync(ServerBridge bridge) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        try {
            bridge.executeOnMainThread(() -> {
                try {
                    LOGGER.info("[NeoBackup] Saving world...");
                    bridge.saveAll();
                    LOGGER.info("[NeoBackup] World saved.");
                    future.complete(null);
                } catch (Exception e) {
                    LOGGER.error("[NeoBackup] Failed to save world: " + e.getMessage());
                    future.completeExceptionally(e);
                } catch (Throwable t) {
                    LOGGER.error("[NeoBackup] Fatal error while saving world: " + t.getMessage(), t);
                    future.completeExceptionally(t);
                }
            });
        } catch (Throwable t) {
            LOGGER.error("[NeoBackup] Failed to schedule world save: " + t.getMessage(), t);
            future.completeExceptionally(t);
        }
        return future;
    }

    private static void createBackup(Path worldPath, Path backupDir, String fileName, String method, NeoBackupConfig config) throws IOException {
        switch (method) {
            case "zstd" -> {
                Path targetFile = backupDir.resolve(fileName + ".tar.zst");
                compressAndPublish(worldPath, targetFile, config, true);
                LOGGER.info("[NeoBackup] Backup saved: " + targetFile);
            }
            case "zip" -> {
                Path targetFile = backupDir.resolve(fileName + ".zip");
                compressAndPublish(worldPath, targetFile, config, false);
                LOGGER.info("[NeoBackup] Backup saved: " + targetFile);
            }
            default -> throw new IllegalArgumentException("Unknown compression method: " + method);
        }
    }

    private static void compressAndPublish(Path worldPath, Path targetFile, NeoBackupConfig config, boolean zstd) throws IOException {
        Path tempFile = targetFile.resolveSibling(targetFile.getFileName() + ".tmp");
        try {
            if (zstd) {
                CompressionUtil.compressWithZstd(worldPath, tempFile, config);
            } else {
                CompressionUtil.compressWithZip(worldPath, tempFile, config);
            }
            try {
                Files.move(tempFile, targetFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable t) {
            deleteTempFile(tempFile);
            if (t instanceof IOException io) throw io;
            if (t instanceof RuntimeException re) throw re;
            if (t instanceof Error err) throw err;
            throw new IOException(t);
        }
    }

    private static void deleteTempFile(Path tempFile) {
        try {
            if (Files.deleteIfExists(tempFile)) {
                LOGGER.warn("[NeoBackup] Deleted incomplete backup file: " + tempFile.getFileName());
            }
        } catch (IOException e) {
            LOGGER.error("[NeoBackup] Failed to delete incomplete backup file " + tempFile.getFileName() + ": " + e.getMessage());
        }
    }

    private static Path getBackupDirectory(NeoBackupConfig config) {
        String backupPathStr = config.getBackupPath();
        Path backupPath = Paths.get(backupPathStr);
        if (!backupPath.isAbsolute()) {
            backupPath = Paths.get(".").resolve(backupPathStr);
        }
        return backupPath.normalize();
    }

    public static void cleanupStaleTempFiles(NeoBackupConfig config) {
        try {
            Path backupDir = getBackupDirectory(config);
            if (!Files.exists(backupDir)) {
                return;
            }
            try (Stream<Path> stream = Files.list(backupDir)) {
                stream.filter(path -> {
                    String name = path.getFileName().toString();
                    return name.startsWith("backup_")
                        && (name.endsWith(".tar.zst.tmp") || name.endsWith(".zip.tmp"));
                }).forEach(BackupManager::deleteTempFile);
            }
        } catch (Exception e) {
            LOGGER.error("[NeoBackup] Failed to cleanup stale temporary files: " + e.getMessage());
        }
    }

    public static void cleanupOldBackups(NeoBackupConfig config) {
        try {
            Path backupDir = getBackupDirectory(config);
            if (Files.exists(backupDir)) {
                cleanupOldBackups(backupDir, config);
            }
        } catch (Exception e) {
            LOGGER.error("[NeoBackup] Failed to cleanup old backups: " + e.getMessage());
        }
    }

    private static void cleanupOldBackups(Path backupDir, NeoBackupConfig config) {
        long maxSizeBytes = (long) config.getMaxBackupSizeGB() * 1024L * 1024L * 1024L;
        cleanupOldBackups(backupDir, config.getMaxBackupCount(), maxSizeBytes);
    }

    static void cleanupOldBackups(Path backupDir, int maxCount, long maxSizeBytes) {
        if (maxCount <= 0 && maxSizeBytes <= 0) {
            return;
        }

        try {
            List<Path> backupFiles = getBackupFiles(backupDir);
            backupFiles.sort(Comparator.comparingLong(path -> {
                try {
                    return Files.getLastModifiedTime(path).toMillis();
                } catch (IOException e) {
                    return 0L;
                }
            }));

            int deleteIndex = 0;

            if (maxSizeBytes > 0) {
                long totalSize = 0;
                for (Path file : backupFiles) {
                    try {
                        totalSize += Files.size(file);
                    } catch (IOException e) {
                        LOGGER.warn("[NeoBackup] Failed to determine size of " + file.getFileName() + ": " + e.getMessage());
                    }
                }

                while (totalSize > maxSizeBytes && deleteIndex < backupFiles.size()) {
                    Path file = backupFiles.get(deleteIndex);
                    long fileSize;
                    try {
                        fileSize = Files.size(file);
                    } catch (IOException e) {
                        LOGGER.warn("[NeoBackup] Failed to determine size of " + file.getFileName() + ": " + e.getMessage());
                        fileSize = 0L;
                    }
                    deleteBackup(file);
                    totalSize -= fileSize;
                    deleteIndex++;
                }
            }

            if (maxCount > 0) {
                int remaining = backupFiles.size() - deleteIndex;
                int excess = remaining - maxCount;
                for (int i = 0; i < excess && deleteIndex < backupFiles.size(); i++) {
                    deleteBackup(backupFiles.get(deleteIndex));
                    deleteIndex++;
                }
            }
        } catch (Exception e) {
            LOGGER.error("[NeoBackup] Failed to cleanup old backups: " + e.getMessage());
        }
    }

    private static List<Path> getBackupFiles(Path backupDir) throws IOException {
        List<Path> backupFiles = new ArrayList<>();
        if (!Files.exists(backupDir)) {
            return backupFiles;
        }

        try (Stream<Path> stream = Files.list(backupDir)) {
            stream.filter(path -> {
                String name = path.getFileName().toString();
                return name.endsWith(".tar.zst") || name.endsWith(".zip");
            }).forEach(backupFiles::add);
        }
        return backupFiles;
    }

    private static void deleteBackup(Path file) {
        try {
            Files.deleteIfExists(file);
            LOGGER.info("[NeoBackup] Deleted old backup: " + file.getFileName());
        } catch (IOException e) {
            LOGGER.error("[NeoBackup] Failed to delete backup " + file.getFileName() + ": " + e.getMessage());
        }
    }

    public static void shutdownExecutor() {
        ExecutorService executor;
        synchronized (EXECUTOR_LOCK) {
            executor = backupExecutor;
            backupExecutor = null;
        }
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
