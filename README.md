# NeoBackup

> **This project is 100% AI-generated with zero human-written code.**

A multi-platform backup solution for Minecraft servers. Supports **NeoForge 1.21**, **Paper 26.2**, and **Fabric 26.4**.

## Features

- Crontab-based scheduled backups
- Skip backup if no players have joined since last backup
- Supports zstd and zip compression
- Auto-delete old backups by count or total size
- Manual force backup command: `/neobackup backup`

## Project Structure

```
common/          Shared logic (config, backup, compression, scheduling)
neoforge/        NeoForge 1.21 mod  →  mods/
paper/           Paper 26.2 plugin  →  plugins/
fabric/          Fabric 26.4 mod    →  mods/
```

## Configuration

### NeoForge

Config file: `config/neobackup-common.toml`

### Paper

Config file: `plugins/NeoBackup-Paper/config.yml`

### Fabric

Config file: `config/neobackup.properties`

Note: In `.properties` files, backslashes are escape characters. For Windows paths, use forward slashes (e.g. `C:/backups`).

### Options

- `cronExpression`: Crontab expression for backup schedule (default: `0 2 * * *`)
- `compressionMethod`: `zstd` or `zip` (default: `zip`)
- `backupPath`: Backup storage path (default: `./backups`)
- `skipIfNoPlayers`: Skip backup if no players since last backup (default: `true`)
- `excludedFiles`: Files/folders to exclude from backup (default: `session.lock`). Supports case-sensitive Java glob patterns (`*`, `**`, `?`, `[abc]`, `{foo,bar}`). Bare names/globs without `/` (e.g. `session.lock`, `region`, `*.tmp`) match a file or folder name at any depth; patterns containing `/` (e.g. `data/advancements`, `data/advancements/**`, `world/region`, `**/cache`) match relative paths at path-component boundaries (a boundary-safe path suffix, and may include the backup root folder name). Matching directories are skipped with their entire subtree; the backup root itself is never excluded. Trailing `/` is ignored, `\` is normalized to `/`, and invalid glob patterns are ignored with a warning. For Fabric `.properties` files, separate multiple entries with commas and use forward slashes (or doubled `\\`) because backslashes are escape characters.
- `maxBackupCount`: Maximum backups to keep, 0 to disable (default: `0`)
- `maxBackupSizeGB`: Maximum total backup size in GB, 0 to disable (default: `0`)

## Commands

| Command | Description | Permission |
|---|---|---|
| `/neobackup backup` | Manual backup | OP level 2 / `neobackup.backup` |
| `/neobackup reload` | Reload config | OP level 2 / `neobackup.reload` |

## Installation

### NeoForge
1. Download `NeoBackup-NeoForge-*.jar` from Releases
2. Place in server's `mods/` folder
3. Start server
4. *(Optional, for zstd with Java25)* Add to JVM start args: `--enable-native-access=com.github.luben.zstd_jni`

### Paper
1. Download `NeoBackup-Paper-*.jar` from Releases
2. Place in server's `plugins/` folder
3. Start server
4. *(Optional, for zstd with Java25)* Add to JVM start args: `--enable-native-access=com.github.luben.zstd_jni`

### Fabric
1. Download `NeoBackup-Fabric-*.jar` from Releases
2. Place in server's `mods/` folder (Fabric API is required)
3. Start server
4. *(Optional, for zstd with Java25)* Add to JVM start args: `--enable-native-access=com.github.luben.zstd_jni`

## Building

Requirements: JDK 25 (SDKMAN recommended)

```bash
# Full build (all variants)
./gradlew build

# NeoForge only
./gradlew :neoforge:build

# Paper only
./gradlew :paper:shadowJar

# Fabric only
./gradlew :fabric:build
```

Build outputs:
- `neoforge/build/libs/NeoBackup-NeoForge-*.jar`
- `paper/build/libs/NeoBackup-Paper-*.jar`
- `fabric/build/libs/NeoBackup-Fabric-*.jar`

## Testing

```bash
# Run common module unit tests
./gradlew :common:test
```



## Requirements

### NeoForge
- Minecraft 1.21
- NeoForge 21.0.167+
- Java 21

### Paper
- Paper 26.2+
- Java 25

### Fabric
- Minecraft 26.4
- Fabric Loader 0.20.1+
- Fabric API 0.169.2+26.4
- Java 25

---

*Built entirely by AI. Zero human code. Full human creativity.*
