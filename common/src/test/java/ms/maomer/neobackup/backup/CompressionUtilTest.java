package ms.maomer.neobackup.backup;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ms.maomer.neobackup.NeoBackupConfig;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import com.github.luben.zstd.ZstdInputStream;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

class CompressionUtilTest {

    private static NeoBackupConfig config(String... excluded) {
        return new NeoBackupConfig("* * * * *", "zip", "./backups", false,
            excluded.length > 0 ? List.of(excluded) : List.of(), 0, 0);
    }

    @Test
    void zstdRoundTrip(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        var targetFile = tempDir.resolve("backup.tar.zst");

        CompressionUtil.compressWithZstd(sourceDir, targetFile, config());
        assertTrue(Files.exists(targetFile));
        assertTrue(Files.size(targetFile) > 0);

        verifyTarContent(targetFile, sourceDir);
    }

    @Test
    void zipRoundTrip(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        var targetFile = tempDir.resolve("backup.zip");

        CompressionUtil.compressWithZip(sourceDir, targetFile, config());
        assertTrue(Files.exists(targetFile));
        assertTrue(Files.size(targetFile) > 0);
    }

    @Test
    void zipArchiveSkipsRootEntryAndUsesPortableNames(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        var targetFile = tempDir.resolve("backup.zip");

        CompressionUtil.compressWithZip(sourceDir, targetFile, config());

        try (var zip = new ZipFile(targetFile.toFile())) {
            Set<String> names = zip.stream().map(java.util.zip.ZipEntry::getName).collect(Collectors.toSet());
            assertFalse(names.contains("/"), "Root directory should not be added as an entry");
            assertTrue(names.contains("level.dat"));
            assertTrue(names.contains("region/"));
            assertTrue(names.contains("region/r.0.0.mca"));
            assertTrue(names.stream().noneMatch(name -> name.startsWith("/") || name.contains("\\")));
        }
    }

    @Test
    void exclusionDoesNotMatchPartialFileName(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.writeString(sourceDir.resolve("session.lock"), "excluded");
        Files.writeString(sourceDir.resolve("mysession.lock"), "keep");
        var targetFile = tempDir.resolve("backup.zip");

        CompressionUtil.compressWithZip(sourceDir, targetFile, config("session.lock"));

        try (var zip = new ZipFile(targetFile.toFile())) {
            Set<String> names = zip.stream().map(java.util.zip.ZipEntry::getName).collect(Collectors.toSet());
            assertFalse(names.contains("session.lock"));
            assertTrue(names.contains("mysession.lock"));
        }
    }

    @Test
    void sourceRootIsNotSkippedByExclusionPattern(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        var targetFile = tempDir.resolve("backup.tar.zst");

        CompressionUtil.compressWithZstd(sourceDir, targetFile, config("world"));

        try (var fis = new FileInputStream(targetFile.toFile());
             var zis = new ZstdInputStream(fis);
             var tis = new TarArchiveInputStream(zis)) {
            boolean foundLevelDat = false;
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                if (entry.getName().equals("level.dat")) {
                    foundLevelDat = true;
                }
            }
            assertTrue(foundLevelDat, "Files inside the source root must still be backed up");
        }
    }

    @Test
    void excludedFilesSkippedInZstd(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.writeString(sourceDir.resolve("session.lock"), "locked");
        var targetFile = tempDir.resolve("backup.tar.zst");

        CompressionUtil.compressWithZstd(sourceDir, targetFile, config("session.lock"));
        assertTrue(Files.exists(targetFile));

        verifyTarExcludes(targetFile, "session.lock");
    }

    @Test
    void wildcardBasenamePatternExcludesMatchingFilesAtAnyDepth(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        Files.createDirectories(sourceDir.resolve("nested"));
        Files.writeString(sourceDir.resolve("level.dat"), "keep");
        Files.writeString(sourceDir.resolve("temp.tmp"), "exclude");
        Files.writeString(sourceDir.resolve("nested/other.tmp"), "exclude");

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile, config("*.tmp"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.contains("temp.tmp"));
        assertFalse(names.contains("nested/other.tmp"));
        assertTrue(names.contains("level.dat"));
    }

    @Test
    void wildcardFolderPatternSkipsWholeSubtree(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.createDirectories(sourceDir.resolve("cache"));
        Files.createDirectories(sourceDir.resolve("nested/cache"));
        Files.createDirectories(sourceDir.resolve("cache-old"));
        Files.writeString(sourceDir.resolve("cache/a.txt"), "a");
        Files.writeString(sourceDir.resolve("nested/cache/b.txt"), "b");
        Files.writeString(sourceDir.resolve("cache-old/c.txt"), "c");

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile, config("cache*"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.stream().anyMatch(name ->
            name.equals("cache/") || name.startsWith("cache/")
                || name.equals("nested/cache/") || name.startsWith("nested/cache/")
                || name.equals("cache-old/") || name.startsWith("cache-old/")));
        assertTrue(names.contains("region/r.0.0.mca"));
    }

    @Test
    void doubleStarCacheMatchesRootAndNestedDirectories(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.createDirectories(sourceDir.resolve("cache"));
        Files.createDirectories(sourceDir.resolve("nested/cache"));
        Files.createDirectories(sourceDir.resolve("cache-old"));
        Files.writeString(sourceDir.resolve("cache/a.txt"), "a");
        Files.writeString(sourceDir.resolve("nested/cache/b.txt"), "b");
        Files.writeString(sourceDir.resolve("cache-old/c.txt"), "c");

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile, config("**/cache"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.stream().anyMatch(name ->
            name.equals("cache/") || name.startsWith("cache/")
                || name.equals("nested/cache/") || name.startsWith("nested/cache/")));
        assertTrue(names.contains("cache-old/c.txt"));
    }

    @Test
    void braceCharacterClassAndQuestionGlobsAreSupported(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        Files.createDirectories(sourceDir);
        for (String name : List.of("foo", "bar", "baz", "a.dat", "b.dat", "c.dat", "file1.txt", "file12.txt")) {
            Files.writeString(sourceDir.resolve(name), name);
        }

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile, config("{foo,bar}", "[ab].dat", "file?.txt"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.contains("foo"));
        assertFalse(names.contains("bar"));
        assertTrue(names.contains("baz"));
        assertFalse(names.contains("a.dat"));
        assertFalse(names.contains("b.dat"));
        assertTrue(names.contains("c.dat"));
        assertFalse(names.contains("file1.txt"));
        assertTrue(names.contains("file12.txt"));
    }

    @Test
    void folderPathExclusionMatchesAtBoundaryAndSkipsSubtree(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.createDirectories(sourceDir.resolve("data/advancements"));
        Files.createDirectories(sourceDir.resolve("other/data/advancements"));
        Files.createDirectories(sourceDir.resolve("data/advancements-extra"));
        Files.writeString(sourceDir.resolve("data/advancements/a.json"), "a");
        Files.writeString(sourceDir.resolve("other/data/advancements/b.json"), "b");
        Files.writeString(sourceDir.resolve("data/advancements-extra/keep.json"), "keep");
        Files.writeString(sourceDir.resolve("data/advancements.json"), "keep");

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile, config("data/advancements"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.stream().anyMatch(name ->
            name.equals("data/advancements/") || name.startsWith("data/advancements/")
                || name.equals("other/data/advancements/") || name.startsWith("other/data/advancements/")));
        assertTrue(names.contains("data/advancements-extra/keep.json"));
        assertTrue(names.contains("data/advancements.json"));
        assertTrue(names.contains("region/r.0.0.mca"));
    }

    @Test
    void trailingDoubleStarPathExcludesDirectoryAndItsContents(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.createDirectories(sourceDir.resolve("data/advancements"));
        Files.createDirectories(sourceDir.resolve("other/data/advancements"));
        Files.createDirectories(sourceDir.resolve("data/advancements-extra"));
        Files.writeString(sourceDir.resolve("data/advancements/a.json"), "a");
        Files.writeString(sourceDir.resolve("other/data/advancements/b.json"), "b");
        Files.writeString(sourceDir.resolve("data/advancements-extra/keep.json"), "keep");

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile, config("data/advancements/**"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.stream().anyMatch(name ->
            name.equals("data/advancements/") || name.startsWith("data/advancements/")
                || name.equals("other/data/advancements/") || name.startsWith("other/data/advancements/")));
        assertTrue(names.contains("data/advancements-extra/keep.json"));
        assertTrue(names.contains("region/r.0.0.mca"));
    }

    @Test
    void pathPatternMayIncludeBackupRootDirectoryName(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        var targetFile = tempDir.resolve("backup.zip");

        CompressionUtil.compressWithZip(sourceDir, targetFile, config("world/region"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.stream().anyMatch(name -> name.equals("region/") || name.startsWith("region/")));
        assertTrue(names.contains("level.dat"));
    }

    @Test
    void bareFolderNameDoesNotMatchPartialComponentName(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.createDirectories(sourceDir.resolve("data"));
        Files.createDirectories(sourceDir.resolve("metadata"));
        Files.writeString(sourceDir.resolve("data/x.txt"), "exclude");
        Files.writeString(sourceDir.resolve("metadata/y.txt"), "keep");
        Files.writeString(sourceDir.resolve("mydata"), "keep");
        Files.writeString(sourceDir.resolve("data.txt"), "keep");

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile, config("data"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.stream().anyMatch(name -> name.equals("data/") || name.startsWith("data/")));
        assertTrue(names.contains("metadata/y.txt"));
        assertTrue(names.contains("mydata"));
        assertTrue(names.contains("data.txt"));
    }

    @Test
    void windowsBackslashesAndTrailingSlashesAreNormalized(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.createDirectories(sourceDir.resolve("data/advancements"));
        Files.writeString(sourceDir.resolve("data/advancements/a.json"), "a");
        Files.writeString(sourceDir.resolve("session.lock"), "locked");

        var targetFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, targetFile,
            config("data\\advancements\\", "session.lock/"));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.stream().anyMatch(name ->
            name.equals("data/advancements/") || name.startsWith("data/advancements/")));
        assertFalse(names.contains("session.lock"));
        assertTrue(names.contains("level.dat"));
    }

    @Test
    void invalidGlobPatternIsIgnoredWithoutFailingBackup(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.writeString(sourceDir.resolve("temp.tmp"), "exclude");
        Files.writeString(sourceDir.resolve("session.lock"), "keep");

        var targetFile = tempDir.resolve("backup.zip");
        assertDoesNotThrow(() -> CompressionUtil.compressWithZip(
            sourceDir, targetFile, config("broken[pattern", "*.tmp")));

        Set<String> names = zipEntries(targetFile);
        assertFalse(names.contains("temp.tmp"));
        assertTrue(names.contains("session.lock"));
        assertTrue(names.contains("level.dat"));
    }

    @Test
    void bothCompressionMethodsHonorExclusionsAndNeverExcludeRoot(@TempDir Path tempDir) throws IOException {
        var sourceDir = tempDir.resolve("world");
        createTestFiles(sourceDir);
        Files.createDirectories(sourceDir.resolve("cache"));
        Files.createDirectories(sourceDir.resolve("nested/cache"));
        Files.createDirectories(sourceDir.resolve("cache-old"));
        Files.createDirectories(sourceDir.resolve("nested/tmp"));
        Files.createDirectories(sourceDir.resolve("data/advancements"));
        Files.createDirectories(sourceDir.resolve("other/data/advancements"));
        Files.createDirectories(sourceDir.resolve("data/advancements-extra"));
        Files.writeString(sourceDir.resolve("session.lock"), "exclude");
        Files.writeString(sourceDir.resolve("mysession.lock"), "keep");
        Files.writeString(sourceDir.resolve("temp.tmp"), "exclude");
        Files.writeString(sourceDir.resolve("nested/tmp/other.tmp"), "exclude");
        Files.writeString(sourceDir.resolve("cache/a.txt"), "exclude");
        Files.writeString(sourceDir.resolve("nested/cache/b.txt"), "exclude");
        Files.writeString(sourceDir.resolve("cache-old/c.txt"), "keep");
        Files.writeString(sourceDir.resolve("data/advancements/a.json"), "exclude");
        Files.writeString(sourceDir.resolve("other/data/advancements/b.json"), "exclude");
        Files.writeString(sourceDir.resolve("data/advancements-extra/keep.json"), "keep");
        Files.writeString(sourceDir.resolve("foo"), "exclude");
        Files.writeString(sourceDir.resolve("bar"), "exclude");
        Files.writeString(sourceDir.resolve("baz"), "keep");

        NeoBackupConfig config = config(
            "session.lock",
            "**/cache",
            "data/advancements/**",
            "*.tmp",
            "{foo,bar}",
            "broken[pattern",
            "world" // must not exclude the source root itself
        );

        var zipFile = tempDir.resolve("backup.zip");
        CompressionUtil.compressWithZip(sourceDir, zipFile, config);
        var zstdFile = tempDir.resolve("backup.tar.zst");
        CompressionUtil.compressWithZstd(sourceDir, zstdFile, config);

        for (Set<String> names : List.of(zipEntries(zipFile), tarEntries(zstdFile))) {
            assertTrue(names.contains("level.dat"));
            assertTrue(names.contains("region/r.0.0.mca"));
            assertFalse(names.contains("session.lock"));
            assertTrue(names.contains("mysession.lock"));
            assertFalse(names.contains("temp.tmp"));
            assertFalse(names.contains("nested/tmp/other.tmp"));
            assertFalse(names.stream().anyMatch(name ->
                name.equals("cache/") || name.startsWith("cache/")
                    || name.equals("nested/cache/") || name.startsWith("nested/cache/")));
            assertTrue(names.contains("cache-old/c.txt"));
            assertFalse(names.stream().anyMatch(name ->
                name.equals("data/advancements/") || name.startsWith("data/advancements/")
                    || name.equals("other/data/advancements/") || name.startsWith("other/data/advancements/")));
            assertTrue(names.contains("data/advancements-extra/keep.json"));
            assertFalse(names.contains("foo"));
            assertFalse(names.contains("bar"));
            assertTrue(names.contains("baz"));
        }
    }

    private void createTestFiles(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("region"));
        Files.writeString(dir.resolve("level.dat"), "level data");
        Files.writeString(dir.resolve("region/r.0.0.mca"), "region data");
    }

    private void verifyTarContent(Path tarFile, Path expectedSource) throws IOException {
        try (var fis = new FileInputStream(tarFile.toFile());
             var zis = new ZstdInputStream(fis);
             var tis = new TarArchiveInputStream(zis)) {
            boolean foundLevelDat = false;
            boolean foundRegion = false;
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                if (entry.getName().equals("level.dat")) foundLevelDat = true;
                if (entry.getName().equals("region/r.0.0.mca")) foundRegion = true;
            }
            assertTrue(foundLevelDat, "level.dat should be in archive");
            assertTrue(foundRegion, "region/r.0.0.mca should be in archive");
        }
    }

    private void verifyTarExcludes(Path tarFile, String excludedName) throws IOException {
        try (var fis = new FileInputStream(tarFile.toFile());
             var zis = new ZstdInputStream(fis);
             var tis = new TarArchiveInputStream(zis)) {
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                assertFalse(entry.getName().contains(excludedName),
                    "Archive should not contain: " + excludedName);
            }
        }
    }

    private Set<String> zipEntries(Path zipFile) throws IOException {
        try (var zip = new ZipFile(zipFile.toFile())) {
            return zip.stream().map(java.util.zip.ZipEntry::getName).collect(Collectors.toSet());
        }
    }

    private Set<String> tarEntries(Path tarFile) throws IOException {
        Set<String> names = new java.util.HashSet<>();
        try (var fis = new FileInputStream(tarFile.toFile());
             var zis = new ZstdInputStream(fis);
             var tis = new TarArchiveInputStream(zis)) {
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                names.add(entry.getName());
            }
        }
        return names;
    }
}
