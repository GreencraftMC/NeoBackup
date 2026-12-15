package ms.maomer.neobackup.backup;

import com.cronutils.model.Cron;
import com.cronutils.model.CronType;
import com.cronutils.model.definition.CronDefinition;
import com.cronutils.model.definition.CronDefinitionBuilder;
import com.cronutils.model.time.ExecutionTime;
import com.cronutils.parser.CronParser;
import ms.maomer.neobackup.NeoBackupConfig;
import ms.maomer.neobackup.ServerBridge;

import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class BackupScheduler {
    private static final Logger LOGGER = LogManager.getLogger("NeoBackup");
    private static final String THREAD_NAME = "NeoBackup Scheduler";
    private static final String STATE_FILE_NAME = ".neobackup_state";
    private static final String STATE_TEMP_FILE_NAME = ".neobackup_state.tmp";

    private final ServerBridge bridge;
    private final Supplier<NeoBackupConfig> configSupplier;
    private volatile NeoBackupConfig config;
    private ScheduledExecutorService scheduler;
    private Cron cron;
    private ScheduledFuture<?> scheduledBackup;
    private final AtomicBoolean hasPlayerJoinedSinceLastBackup = new AtomicBoolean(true);
    private final AtomicLong joinSequence = new AtomicLong();
    private final Object lock = new Object();
    private final Object stateLock = new Object();
    private volatile boolean stateDirty;

    public BackupScheduler(ServerBridge bridge, Supplier<NeoBackupConfig> configSupplier) {
        this.bridge = bridge;
        this.configSupplier = configSupplier;
    }

    public void init() {
        synchronized (lock) {
            if (scheduler != null && !scheduler.isShutdown()) {
                throw new IllegalStateException("Backup scheduler already initialized");
            }
            NeoBackupConfig newConfig = configSupplier.get();
            Cron newCron = parseCronExpression(newConfig);
            config = newConfig;
            cron = newCron;
            loadState();
            ScheduledExecutorService newScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, THREAD_NAME);
                thread.setDaemon(true);
                return thread;
            });
            scheduler = newScheduler;
            try {
                scheduleNextBackup();
            } catch (RuntimeException e) {
                scheduledBackup = null;
                scheduler = null;
                newScheduler.shutdownNow();
                throw e;
            }
            BackupManager.cleanupStaleTempFiles(newConfig);
            BackupManager.cleanupOldBackups(newConfig);
        }
        LOGGER.info("[NeoBackup] Backup scheduler initialized");
    }

    private Cron parseCronExpression(NeoBackupConfig targetConfig) {
        String cronExpr = targetConfig.getCronExpression();
        try {
            CronDefinition definition = CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX);
            CronParser parser = new CronParser(definition);
            Cron parsedCron = parser.parse(cronExpr);
            parsedCron.validate();
            LOGGER.info("[NeoBackup] Cron expression: " + cronExpr);
            return parsedCron;
        } catch (RuntimeException e) {
            LOGGER.error("[NeoBackup] Invalid cron expression: " + cronExpr);
            throw new IllegalArgumentException("Invalid cron expression: " + cronExpr, e);
        }
    }

    private void scheduleNextBackup() {
        synchronized (lock) {
            if (scheduledBackup != null && !scheduledBackup.isDone()) {
                scheduledBackup.cancel(false);
            }
            scheduledBackup = null;

            if (cron == null || scheduler == null || scheduler.isShutdown()) {
                LOGGER.warn("[NeoBackup] Scheduler not initialized");
                return;
            }

            ZonedDateTime now = ZonedDateTime.now();
            ExecutionTime executionTime = ExecutionTime.forCron(cron);
            executionTime.timeToNextExecution(now).ifPresentOrElse(
                delay -> {
                    long delayMillis = delay.toMillis();
                    LOGGER.info("[NeoBackup] Next backup in: " + (delayMillis / 3600000) + "h "
                        + ((delayMillis % 3600000) / 60000) + "m");

                    try {
                        scheduledBackup = scheduler.schedule(() -> {
                            try {
                                performScheduledBackup();
                            } catch (Throwable t) {
                                LOGGER.error("[NeoBackup] Scheduled backup failed: " + t.getMessage(), t);
                            } finally {
                                scheduleNextBackup();
                            }
                        }, delayMillis, TimeUnit.MILLISECONDS);
                    } catch (RejectedExecutionException e) {
                        LOGGER.warn("[NeoBackup] Scheduler is shutting down, could not schedule next backup");
                    }
                },
                () -> LOGGER.warn("[NeoBackup] Could not determine next backup time")
            );
        }
    }

    private void performScheduledBackup() {
        if (shouldSkipBackup()) {
            LOGGER.info("[NeoBackup] Skipping: no players since last backup");
            return;
        }

        long startJoinSequence = joinSequence.get();
        BackupManager.performBackup(bridge, config, false).whenComplete((ignored, error) -> {
            if (error != null) {
                LOGGER.error("[NeoBackup] Scheduled backup failed: " + error.getMessage(), error);
            } else {
                markBackupCompleted(startJoinSequence);
            }
        });
    }

    private void markBackupCompleted(long startJoinSequence) {
        if (joinSequence.get() != startJoinSequence) {
            return;
        }
        if (hasPlayerJoinedSinceLastBackup.getAndSet(false)) {
            saveState();
        }
    }

    public void playerJoined() {
        joinSequence.incrementAndGet();
        hasPlayerJoinedSinceLastBackup.set(true);
        saveState();
        LOGGER.info("[NeoBackup] Player joined, backup enabled");
    }

    private boolean shouldSkipBackup() {
        NeoBackupConfig current = config;
        if (current == null || !current.isSkipIfNoPlayers()) {
            return false;
        }
        return !hasPlayerJoinedSinceLastBackup.get();
    }

    public CompletableFuture<Void> forceBackup() {
        LOGGER.info("[NeoBackup] Forced backup requested");
        long startJoinSequence = joinSequence.get();
        return BackupManager.performBackup(bridge, config, true).whenComplete((ignored, error) -> {
            if (error == null) {
                markBackupCompleted(startJoinSequence);
            }
        });
    }

    public void reload() {
        synchronized (lock) {
            NeoBackupConfig newConfig = configSupplier.get();
            Cron newCron = parseCronExpression(newConfig);
            config = newConfig;
            cron = newCron;
            scheduleNextBackup();
            BackupManager.cleanupOldBackups(newConfig);
        }
        LOGGER.info("[NeoBackup] Config reloaded");
    }

    private Path getStateFilePath() {
        String backupPathStr = config.getBackupPath();
        Path backupPath = Paths.get(backupPathStr);
        if (!backupPath.isAbsolute()) {
            backupPath = Paths.get(".").resolve(backupPathStr);
        }
        return backupPath.resolve(STATE_FILE_NAME);
    }

    private void loadState() {
        synchronized (stateLock) {
            try {
                Path stateFile = getStateFilePath();
                if (!Files.exists(stateFile)) {
                    LOGGER.info("[NeoBackup] No state file found, will backup on first run");
                    hasPlayerJoinedSinceLastBackup.set(true);
                    return;
                }
                String content = Files.readString(stateFile, StandardCharsets.UTF_8).trim();
                if (content.equalsIgnoreCase("true")) {
                    hasPlayerJoinedSinceLastBackup.set(true);
                    LOGGER.info("[NeoBackup] Loaded player state: true");
                } else if (content.equalsIgnoreCase("false")) {
                    hasPlayerJoinedSinceLastBackup.set(false);
                    LOGGER.info("[NeoBackup] Loaded player state: false");
                } else {
                    LOGGER.warn("[NeoBackup] Invalid or corrupt state file, assuming player activity");
                    hasPlayerJoinedSinceLastBackup.set(true);
                    saveState();
                }
            } catch (Exception e) {
                LOGGER.warn("[NeoBackup] Failed to load state: " + e.getMessage() + ", assuming player activity");
                hasPlayerJoinedSinceLastBackup.set(true);
                saveState();
            }
        }
    }

    private void saveState() {
        synchronized (stateLock) {
            stateDirty = true;
            flushStateLocked(false);
        }
    }

    private void flushStateLocked(boolean sync) {
        Path tempFile = null;
        try {
            Path stateFile = getStateFilePath();
            Path parent = stateFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            tempFile = stateFile.resolveSibling(STATE_TEMP_FILE_NAME);
            OpenOption[] opts = sync
                ? new OpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, StandardOpenOption.SYNC}
                : new OpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE};
            Files.writeString(tempFile, String.valueOf(hasPlayerJoinedSinceLastBackup.get()), StandardCharsets.UTF_8, opts);
            try {
                Files.move(tempFile, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }
            stateDirty = false;
        } catch (Exception e) {
            LOGGER.error("[NeoBackup] Failed to save state: " + e.getMessage());
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void shutdown() {
        ScheduledExecutorService currentScheduler;
        synchronized (lock) {
            currentScheduler = scheduler;
            scheduler = null;
            if (scheduledBackup != null) {
                scheduledBackup.cancel(false);
                scheduledBackup = null;
            }
        }
        if (currentScheduler != null) {
            currentScheduler.shutdown();
            try {
                if (!currentScheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                    currentScheduler.shutdownNow();
                }
            } catch (InterruptedException e) {
                currentScheduler.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        synchronized (stateLock) {
            if (stateDirty) {
                flushStateLocked(true);
            }
        }
        BackupManager.shutdownExecutor();
    }
}
