package ms.maomer.neobackup.backup;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ms.maomer.neobackup.NeoBackupConfig;
import ms.maomer.neobackup.ServerBridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

class BackupManagerTest {

    @Test
    void cleanupByCount(@TempDir Path tempDir) throws IOException {
        createBackupFiles(tempDir, 10, ".zip");

        var config = new NeoBackupConfig("* * * * *", "zip",
            tempDir.toAbsolutePath().toString(), false, List.of(), 3, 0);

        BackupManager.cleanupOldBackups(config);

        try (var files = Files.list(tempDir)) {
            long remaining = files.filter(p -> p.toString().endsWith(".zip")).count();
            assertEquals(3, remaining, "Should keep only 3 backups");
        }
    }

    @Test
    void cleanupBySizeRemovesOldestBackupsUntilUnderLimit(@TempDir Path tempDir) throws IOException {
        Path oldest = tempDir.resolve("backup_1.zip");
        Path middle = tempDir.resolve("backup_2.zip");
        Path newest = tempDir.resolve("backup_3.zip");
        Files.writeString(oldest, "a".repeat(500));
        Files.writeString(middle, "b".repeat(300));
        Files.writeString(newest, "c".repeat(200));
        Files.setLastModifiedTime(oldest, FileTime.from(Instant.now().minusSeconds(30)));
        Files.setLastModifiedTime(middle, FileTime.from(Instant.now().minusSeconds(20)));
        Files.setLastModifiedTime(newest, FileTime.from(Instant.now().minusSeconds(10)));

        BackupManager.cleanupOldBackups(tempDir, 0, 600);

        assertFalse(Files.exists(oldest));
        assertTrue(Files.exists(middle));
        assertTrue(Files.exists(newest));
    }

    @Test
    void noCleanupWhenLimitsDisabled(@TempDir Path tempDir) throws IOException {
        createBackupFiles(tempDir, 5, ".zip");

        var config = new NeoBackupConfig("* * * * *", "zip",
            tempDir.toAbsolutePath().toString(), false, List.of(), 0, 0);

        BackupManager.cleanupOldBackups(config);
        assertEquals(5, Files.list(tempDir).filter(p -> p.toString().endsWith(".zip")).count());
    }

    @Test
    void successfulBackupUsesTemporaryFileThenPublishesFinal(@TempDir Path tempDir) throws Exception {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Files.writeString(worldDir.resolve("level.dat"), "level data");
        Path backupDir = tempDir.resolve("backups");
        var config = new NeoBackupConfig("* * * * *", "zstd",
            backupDir.toString(), false, List.of(), 0, 0);

        BackupManager.performBackup(bridgeFor(worldDir), config, true).get(10, TimeUnit.SECONDS);

        try (var files = Files.list(backupDir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(1, names.size(), "Expected exactly one backup file");
            assertTrue(names.get(0).endsWith(".tar.zst"), "Expected final zstd backup, got: " + names.get(0));
            assertFalse(names.get(0).endsWith(".tmp"));
        }
    }

    @Test
    void failedBackupDeletesTemporaryFile(@TempDir Path tempDir) throws Exception {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Files.createSymbolicLink(worldDir.resolve("broken"), tempDir.resolve("does-not-exist"));
        Path backupDir = tempDir.resolve("backups");
        var config = new NeoBackupConfig("* * * * *", "zstd",
            backupDir.toString(), false, List.of(), 0, 0);

        var future = BackupManager.performBackup(bridgeFor(worldDir), config, true);
        assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));

        try (var files = Files.list(backupDir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertTrue(names.isEmpty(), "Failed backup should not leave files behind, got: " + names);
        }
    }

    @Test
    void saveFailureCompletesFutureExceptionally(@TempDir Path tempDir) throws IOException {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Path backupDir = tempDir.resolve("backups");
        var config = new NeoBackupConfig("* * * * *", "zip",
            backupDir.toString(), false, List.of(), 0, 0);
        ServerBridge bridge = new ServerBridge() {
            @Override
            public Path worldsRootPath() {
                return worldDir;
            }

            @Override
            public void saveAll() {
                throw new IllegalStateException("save failed");
            }

            @Override
            public void executeOnMainThread(Runnable task) {
                task.run();
            }
        };

        var future = BackupManager.performBackup(bridge, config, true);
        assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
        assertFalse(Files.exists(backupDir));
    }

    @Test
    void saveSchedulingFailureCompletesFutureExceptionally(@TempDir Path tempDir) throws IOException {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Path backupDir = tempDir.resolve("backups");
        var config = new NeoBackupConfig("* * * * *", "zip",
            backupDir.toString(), false, List.of(), 0, 0);
        ServerBridge bridge = new ServerBridge() {
            @Override
            public Path worldsRootPath() {
                return worldDir;
            }

            @Override
            public void saveAll() {
            }

            @Override
            public void executeOnMainThread(Runnable task) {
                throw new RejectedExecutionException("server stopped");
            }
        };

        var future = assertDoesNotThrow(() -> BackupManager.performBackup(bridge, config, true));
        assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
        assertFalse(Files.exists(backupDir));
    }

    @Test
    void missingWorldFailsBackup(@TempDir Path tempDir) throws IOException {
        Path missingWorld = tempDir.resolve("missing-world");
        Path backupDir = tempDir.resolve("backups");
        var config = new NeoBackupConfig("* * * * *", "zip",
            backupDir.toString(), false, List.of(), 0, 0);

        var future = BackupManager.performBackup(bridgeFor(missingWorld), config, true);
        assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
        assertFalse(Files.exists(backupDir));
    }

    @Test
    void backupWorksAfterExecutorShutdown(@TempDir Path tempDir) throws Exception {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Files.writeString(worldDir.resolve("level.dat"), "level data");
        Path backupDir = tempDir.resolve("backups");
        var config = new NeoBackupConfig("* * * * *", "zip",
            backupDir.toString(), false, List.of(), 0, 0);

        BackupManager.shutdownExecutor();
        BackupManager.performBackup(bridgeFor(worldDir), config, true).get(10, TimeUnit.SECONDS);

        try (var files = Files.list(backupDir)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().endsWith(".zip")));
        }
    }

    @Test
    void cleanupStaleTempFilesOnlyRemovesBackupTemps(@TempDir Path tempDir) throws IOException {
        Files.createDirectories(tempDir.resolve("backup_old.tar.zst.tmp"));
        Files.writeString(tempDir.resolve("backup_old.zip.tmp"), "partial");
        Files.writeString(tempDir.resolve("backup_old.tar.zst"), "final");
        Files.writeString(tempDir.resolve("unrelated.tmp"), "keep");
        var config = new NeoBackupConfig("* * * * *", "zip",
            tempDir.toString(), false, List.of(), 0, 0);

        BackupManager.cleanupStaleTempFiles(config);

        assertFalse(Files.exists(tempDir.resolve("backup_old.tar.zst.tmp")));
        assertFalse(Files.exists(tempDir.resolve("backup_old.zip.tmp")));
        assertTrue(Files.exists(tempDir.resolve("backup_old.tar.zst")));
        assertTrue(Files.exists(tempDir.resolve("unrelated.tmp")));
    }

    private ServerBridge bridgeFor(Path worldPath) {
        return new ServerBridge() {
            @Override
            public Path worldsRootPath() {
                return worldPath;
            }

            @Override
            public void saveAll() {
            }

            @Override
            public void executeOnMainThread(Runnable task) {
                task.run();
            }
        };
    }

    private void createBackupFiles(Path dir, int count, String suffix) throws IOException {
        for (int i = 0; i < count; i++) {
            var file = dir.resolve("backup_" + i + suffix);
            Files.writeString(file, "data-" + i);
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(i)));
        }
    }
}
