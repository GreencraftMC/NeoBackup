package ms.maomer.neobackup;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class FabricConfigLoaderTest {

    @Test
    void createsDefaultConfigWhenMissing(@TempDir Path tempDir) throws IOException {
        Path configPath = tempDir.resolve("config").resolve("neobackup.properties");

        NeoBackupConfig config = new FabricConfigLoader(configPath).get();

        assertTrue(Files.exists(configPath));
        assertEquals("0 2 * * *", config.getCronExpression());
        assertEquals("zip", config.getCompressionMethod());
        assertEquals("./backups", config.getBackupPath());
        assertTrue(config.isSkipIfNoPlayers());
        assertEquals(List.of("session.lock"), config.getExcludedFiles());
        assertEquals(0, config.getMaxBackupCount());
        assertEquals(0, config.getMaxBackupSizeGB());
    }

    @Test
    void parsesCustomConfigValues(@TempDir Path tempDir) throws IOException {
        Path configPath = tempDir.resolve("neobackup.properties");
        Files.writeString(configPath, """
            cronExpression=0 */6 * * *
            compressionMethod=zstd
            backupPath=/var/backups
            skipIfNoPlayers=false
            excludedFiles=session.lock, region, data/advancements
            maxBackupCount=5
            maxBackupSizeGB=10
            """, StandardCharsets.UTF_8);

        NeoBackupConfig config = new FabricConfigLoader(configPath).get();

        assertEquals("0 */6 * * *", config.getCronExpression());
        assertEquals("zstd", config.getCompressionMethod());
        assertEquals("/var/backups", config.getBackupPath());
        assertFalse(config.isSkipIfNoPlayers());
        assertEquals(List.of("session.lock", "region", "data/advancements"), config.getExcludedFiles());
        assertEquals(5, config.getMaxBackupCount());
        assertEquals(10, config.getMaxBackupSizeGB());
    }

    @Test
    void malformedUnicodeEscapeFallsBackToDefaults(@TempDir Path tempDir) throws IOException {
        Path configPath = tempDir.resolve("neobackup.properties");
        Files.writeString(configPath, "cronExpression=\\uZZZZ\nbackupPath=/custom\n", StandardCharsets.UTF_8);

        NeoBackupConfig config = assertDoesNotThrow(() -> new FabricConfigLoader(configPath).get());

        assertEquals("0 2 * * *", config.getCronExpression());
        assertEquals("./backups", config.getBackupPath());
    }

    @Test
    void invalidBackupPathFallsBackToDefault(@TempDir Path tempDir) throws IOException {
        Path configPath = tempDir.resolve("neobackup.properties");
        Files.writeString(configPath, "backupPath=bad" + (char) 0 + "path\n", StandardCharsets.UTF_8);

        NeoBackupConfig config = assertDoesNotThrow(() -> new FabricConfigLoader(configPath).get());

        assertEquals("./backups", config.getBackupPath());
    }

    @Test
    void utf8BomIsIgnored(@TempDir Path tempDir) throws IOException {
        Path configPath = tempDir.resolve("neobackup.properties");
        Files.writeString(configPath, (char) 0xFEFF + "cronExpression=0 3 * * *\ncompressionMethod=zstd\n",
            StandardCharsets.UTF_8);

        NeoBackupConfig config = new FabricConfigLoader(configPath).get();

        assertEquals("0 3 * * *", config.getCronExpression());
        assertEquals("zstd", config.getCompressionMethod());
    }

    @Test
    void invalidBooleansAndNumbersUseDefaultsAndClampNegatives(@TempDir Path tempDir) throws IOException {
        Path configPath = tempDir.resolve("neobackup.properties");
        Files.writeString(configPath, """
            skipIfNoPlayers=maybe
            maxBackupCount=abc
            maxBackupSizeGB=-5
            """, StandardCharsets.UTF_8);

        NeoBackupConfig config = new FabricConfigLoader(configPath).get();

        assertTrue(config.isSkipIfNoPlayers());
        assertEquals(0, config.getMaxBackupCount());
        assertEquals(0, config.getMaxBackupSizeGB());
    }

    @Test
    void blankValuesUseDefaults(@TempDir Path tempDir) throws IOException {
        Path configPath = tempDir.resolve("neobackup.properties");
        Files.writeString(configPath, """
            cronExpression=
            compressionMethod=
            backupPath=
            """, StandardCharsets.UTF_8);

        NeoBackupConfig config = new FabricConfigLoader(configPath).get();

        assertEquals("0 2 * * *", config.getCronExpression());
        assertEquals("zip", config.getCompressionMethod());
        assertEquals("./backups", config.getBackupPath());
    }
}
