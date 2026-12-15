package ms.maomer.neobackup.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ms.maomer.neobackup.NeoBackupConfig;
import ms.maomer.neobackup.ServerBridge;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

class BackupSchedulerTest {

    private ServerBridge bridge;
    private Supplier<NeoBackupConfig> configSupplier;
    private BackupScheduler scheduler;

    @BeforeEach
    void setUp() {
        bridge = mock(ServerBridge.class);
        when(bridge.worldsRootPath()).thenReturn(Path.of("."));
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(bridge).executeOnMainThread(any());
    }

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    @Test
    void initWithValidCron() {
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            "./backups", false, List.of(), 0, 0);
        scheduler = new BackupScheduler(bridge, configSupplier);
        assertDoesNotThrow(() -> scheduler.init());
    }

    @Test
    void initWithInvalidCronThrows() {
        configSupplier = () -> new NeoBackupConfig("not-a-cron", "zip",
            "./backups", false, List.of(), 0, 0);
        scheduler = new BackupScheduler(bridge, configSupplier);
        assertThrows(IllegalArgumentException.class,
            () -> scheduler.init());
    }

    @Test
    void forceBackupAfterInit(@TempDir Path tempDir) {
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            tempDir.toAbsolutePath().toString(), false, List.of(), 0, 0);
        scheduler = new BackupScheduler(bridge, configSupplier);
        scheduler.init();
        assertDoesNotThrow(() -> scheduler.forceBackup());
        verify(bridge, atLeastOnce()).saveAll();
    }

    @Test
    void reloadUpdatesCron() {
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            "./backups", false, List.of(), 0, 0);
        scheduler = new BackupScheduler(bridge, configSupplier);
        scheduler.init();
        assertDoesNotThrow(() -> scheduler.reload());
    }

    @Test
    void playerJoinedDoesNotThrow() {
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            "./backups", false, List.of(), 0, 0);
        scheduler = new BackupScheduler(bridge, configSupplier);
        scheduler.init();
        assertDoesNotThrow(() -> scheduler.playerJoined());
    }

    @Test
    void reloadWithInvalidCronKeepsPreviousConfig(@TempDir Path tempDir) throws Exception {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Files.writeString(worldDir.resolve("level.dat"), "level data");
        when(bridge.worldsRootPath()).thenReturn(worldDir);
        Path oldBackupDir = tempDir.resolve("old-backups");
        Path newBackupDir = tempDir.resolve("new-backups");
        AtomicReference<NeoBackupConfig> current = new AtomicReference<>(
            new NeoBackupConfig("0 */5 * * *", "zip", oldBackupDir.toString(), false, List.of(), 0, 0));

        scheduler = new BackupScheduler(bridge, current::get);
        scheduler.init();

        current.set(new NeoBackupConfig("not-a-cron", "zip", newBackupDir.toString(), false, List.of(), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> scheduler.reload());

        scheduler.forceBackup().get(10, TimeUnit.SECONDS);
        try (var files = Files.list(oldBackupDir)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().endsWith(".zip")));
        }
        assertFalse(Files.exists(newBackupDir));
    }

    @Test
    void stateFileRecoversFromCorruptionAndIsWrittenAtomically(@TempDir Path tempDir) throws Exception {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Files.writeString(worldDir.resolve("level.dat"), "level data");
        when(bridge.worldsRootPath()).thenReturn(worldDir);
        Path backupDir = tempDir.resolve("backups");
        Files.createDirectories(backupDir);
        Path stateFile = backupDir.resolve(".neobackup_state");
        Files.writeString(stateFile, "corrupt");
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            backupDir.toString(), false, List.of(), 0, 0);

        scheduler = new BackupScheduler(bridge, configSupplier);
        scheduler.init();
        assertEquals("true", Files.readString(stateFile).trim());

        scheduler.playerJoined();
        assertEquals("true", Files.readString(stateFile).trim());

        scheduler.forceBackup().get(10, TimeUnit.SECONDS);
        assertEquals("false", Files.readString(stateFile).trim());
        assertFalse(Files.exists(backupDir.resolve(".neobackup_state.tmp")));
    }

    @Test
    void initWithInvalidBackupPathDoesNotThrow(@TempDir Path tempDir) {
        when(bridge.worldsRootPath()).thenReturn(tempDir);
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            "bad" + (char) 0 + "path", false, List.of(), 0, 0);
        scheduler = new BackupScheduler(bridge, configSupplier);
        assertDoesNotThrow(() -> scheduler.init());
    }

    @Test
    void failedForceBackupKeepsPlayerActivityFlag(@TempDir Path tempDir) throws Exception {
        Path worldDir = tempDir.resolve("world");
        Files.createDirectories(worldDir);
        Files.writeString(worldDir.resolve("level.dat"), "level data");
        when(bridge.worldsRootPath()).thenReturn(worldDir);
        Path backupDir = tempDir.resolve("backups");
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            backupDir.toString(), false, List.of(), 0, 0);

        scheduler = new BackupScheduler(bridge, configSupplier);
        scheduler.init();
        scheduler.playerJoined();
        Path stateFile = backupDir.resolve(".neobackup_state");
        assertEquals("true", Files.readString(stateFile).trim());

        doThrow(new IllegalStateException("save failed")).when(bridge).saveAll();
        assertThrows(ExecutionException.class,
            () -> scheduler.forceBackup().get(10, TimeUnit.SECONDS));
        assertEquals("true", Files.readString(stateFile).trim());

        doNothing().when(bridge).saveAll();
        scheduler.forceBackup().get(10, TimeUnit.SECONDS);
        assertEquals("false", Files.readString(stateFile).trim());
    }

    @Test
    void shutdownIsIdempotent() {
        configSupplier = () -> new NeoBackupConfig("0 */5 * * *", "zip",
            "./backups", false, List.of(), 0, 0);
        scheduler = new BackupScheduler(bridge, configSupplier);
        scheduler.init();
        scheduler.shutdown();
        assertDoesNotThrow(() -> scheduler.shutdown());
    }
}
