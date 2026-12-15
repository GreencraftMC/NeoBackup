package ms.maomer.neobackup;

import net.fabricmc.loader.api.FabricLoader;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.function.Supplier;

public class FabricConfigLoader implements Supplier<NeoBackupConfig> {

    private static final Logger LOGGER = LogManager.getLogger("NeoBackup");

    private static final String CRON_EXPRESSION = "cronExpression";
    private static final String COMPRESSION_METHOD = "compressionMethod";
    private static final String BACKUP_PATH = "backupPath";
    private static final String SKIP_IF_NO_PLAYERS = "skipIfNoPlayers";
    private static final String EXCLUDED_FILES = "excludedFiles";
    private static final String MAX_BACKUP_COUNT = "maxBackupCount";
    private static final String MAX_BACKUP_SIZE_GB = "maxBackupSizeGB";

    private static final String DEFAULT_CRON_EXPRESSION = "0 2 * * *";
    private static final String DEFAULT_COMPRESSION_METHOD = "zip";
    private static final String DEFAULT_BACKUP_PATH = "./backups";
    private static final boolean DEFAULT_SKIP_IF_NO_PLAYERS = true;
    private static final String DEFAULT_EXCLUDED_FILES = "session.lock";
    private static final int DEFAULT_MAX_BACKUP_COUNT = 0;
    private static final int DEFAULT_MAX_BACKUP_SIZE_GB = 0;

    private static final String DEFAULT_CONFIG = """
        # NeoBackup Configuration
        # Crontab expression for backup schedule.
        # Format: minute hour dayOfMonth month dayOfWeek
        # Examples:
        #   '0 2 * * *'     - Daily at 2:00 AM
        #   '0 */6 * * *'   - Every 6 hours
        #   '0 0 * * 0'     - Every Sunday at midnight
        #   '30 4 * * 1-5'  - Weekdays at 4:30 AM
        #   '0 0 1 * *'     - First day of each month
        #   '0 */2 * * *'   - Every 2 hours
        #   '0 0 * * 1,4'   - Monday and Thursday at midnight
        cronExpression=0 2 * * *

        # Compression method: 'zstd' or 'zip'
        # Zstd is faster and more efficient, but may not be supported on all platforms.
        compressionMethod=zip

        # Backup storage path. Relative to server directory or absolute path.
        # For Windows paths in .properties use forward slashes (e.g. C:/backups).
        backupPath=./backups

        # Skip backup if no players have joined since last backup
        skipIfNoPlayers=true

        # Comma-separated list of files/folders to exclude from backup.
        # Supports case-sensitive Java glob patterns (*, **, ?, [abc], {foo,bar}).
        # Bare names/globs (e.g. session.lock, region, *.tmp) match a file or
        # folder name at any depth. Patterns with '/' (e.g. **/cache, data/advancements,
        # data/advancements/**, world/region) match relative paths at path-component
        # boundaries (boundary-safe path suffixes, and may include the backup root name).
        # Matching directories are skipped with their whole subtree; the backup root is
        # never excluded. Trailing '/' is ignored, Windows backslashes are normalized to
        # '/', and invalid glob patterns are ignored with a warning.
        # In .properties files, use forward slashes (backslash is an escape character).
        # Examples: session.lock, region, *.tmp, **/cache, data/advancements/**, {foo,bar}
        excludedFiles=session.lock

        # Maximum number of backups to keep (0 = unlimited)
        maxBackupCount=0

        # Maximum total backup directory size in GB (0 = unlimited)
        maxBackupSizeGB=0
        """;

    private final Path configPath;

    public FabricConfigLoader() {
        this(FabricLoader.getInstance().getConfigDir().resolve("neobackup.properties"));
    }

    public FabricConfigLoader(Path configPath) {
        this.configPath = configPath;
    }

    public Path getConfigPath() {
        return configPath;
    }

    @Override
    public NeoBackupConfig get() {
        ensureConfigFile();

        Properties properties = new Properties();
        try {
            String content = Files.readString(configPath, StandardCharsets.UTF_8);
            if (!content.isEmpty() && content.charAt(0) == 0xFEFF) {
                content = content.substring(1);
            }
            properties.load(new StringReader(content));
        } catch (IOException e) {
            LOGGER.error("[NeoBackup] Failed to read config file " + configPath + ": " + e.getMessage());
        } catch (IllegalArgumentException e) {
            LOGGER.error("[NeoBackup] Invalid properties syntax in config file " + configPath + ", using defaults: " + e.getMessage());
            properties.clear();
        }

        String cronExpression = properties.getProperty(CRON_EXPRESSION, DEFAULT_CRON_EXPRESSION).trim();
        if (cronExpression.isEmpty()) {
            cronExpression = DEFAULT_CRON_EXPRESSION;
        }

        String compressionMethod = properties.getProperty(COMPRESSION_METHOD, DEFAULT_COMPRESSION_METHOD).trim();
        if (compressionMethod.isEmpty()) {
            compressionMethod = DEFAULT_COMPRESSION_METHOD;
        }

        String backupPath = parseBackupPath(properties.getProperty(BACKUP_PATH, DEFAULT_BACKUP_PATH));

        boolean skipIfNoPlayers = parseBoolean(
            properties.getProperty(SKIP_IF_NO_PLAYERS),
            DEFAULT_SKIP_IF_NO_PLAYERS,
            SKIP_IF_NO_PLAYERS
        );

        List<String> excludedFiles = parseList(
            properties.getProperty(EXCLUDED_FILES, DEFAULT_EXCLUDED_FILES)
        );

        int maxBackupCount = parseInteger(
            properties.getProperty(MAX_BACKUP_COUNT),
            DEFAULT_MAX_BACKUP_COUNT,
            MAX_BACKUP_COUNT
        );
        int maxBackupSizeGB = parseInteger(
            properties.getProperty(MAX_BACKUP_SIZE_GB),
            DEFAULT_MAX_BACKUP_SIZE_GB,
            MAX_BACKUP_SIZE_GB
        );

        return new NeoBackupConfig(
            cronExpression,
            compressionMethod,
            backupPath,
            skipIfNoPlayers,
            excludedFiles,
            maxBackupCount,
            maxBackupSizeGB
        );
    }

    private void ensureConfigFile() {
        try {
            if (Files.exists(configPath)) {
                return;
            }
            Path parent = configPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(configPath, DEFAULT_CONFIG, StandardCharsets.UTF_8);
            LOGGER.info("[NeoBackup] Created default config file: " + configPath);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[NeoBackup] Failed to create config file " + configPath + ": " + e.getMessage());
        }
    }

    private static String parseBackupPath(String value) {
        if (value == null) {
            return DEFAULT_BACKUP_PATH;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return DEFAULT_BACKUP_PATH;
        }
        try {
            Paths.get(trimmed);
            return trimmed;
        } catch (InvalidPathException e) {
            LOGGER.warn("[NeoBackup] Invalid backupPath '" + value + "', using default "
                + DEFAULT_BACKUP_PATH + ": " + e.getMessage());
            return DEFAULT_BACKUP_PATH;
        }
    }

    private static boolean parseBoolean(String value, boolean defaultValue, String key) {
        if (value == null) {
            return defaultValue;
        }
        String trimmed = value.trim();
        if (trimmed.equalsIgnoreCase("true")) {
            return true;
        }
        if (trimmed.equalsIgnoreCase("false")) {
            return false;
        }
        LOGGER.warn("[NeoBackup] Invalid boolean for " + key + ": '" + value + "', using default " + defaultValue);
        return defaultValue;
    }

    private static int parseInteger(String value, int defaultValue, String key) {
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            LOGGER.warn("[NeoBackup] Invalid integer for " + key + ": '" + value + "', using default " + defaultValue);
            return defaultValue;
        }
    }

    private static List<String> parseList(String value) {
        if (value == null) {
            return List.of(DEFAULT_EXCLUDED_FILES);
        }
        return Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(item -> !item.isEmpty())
            .toList();
    }
}
